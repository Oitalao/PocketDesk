/*
 * libpocketdeskscard.so — "token do host devolvido ao host" (PocketDesk).
 *
 * Módulo WinSCard para o FreeRDP (/winscard-module:libpocketdeskscard.so). Dentro de uma sessão
 * RDP o Windows manda toda chamada de cartão inteligente ao cliente (canal RDPDR/SCARD). O
 * Android não tem PC/SC; o token está plugado no próprio notebook. Este módulo repassa cada
 * chamada SCard*, por uma conexão TCP persistente, ao serviço PocketDeskToken (sessão 0 do
 * notebook), que executa no winscard.dll local e devolve o resultado.
 *
 * Configuração por variáveis de ambiente (o app define antes de conectar):
 *   POCKETDESK_SCARD_HOST     endereço do serviço (o mesmo host da conexão RDP)
 *   POCKETDESK_SCARD_PORT     porta (padrão 43893)
 *   POCKETDESK_SCARD_SEGREDO  segredo compartilhado, 64 dígitos hexadecimais
 *
 * Protocolo (little-endian):
 *   handshake: servidor -> "ITXS" u32 versão(1) nonce[32]; cliente -> HMAC-SHA256(segredo,
 *              "ITXS1"||nonce); servidor -> u32 0 (aceito) ou fecha.
 *   handshake v2 (desde o app 1.3, autenticação mútua; o serviço aceita os dois):
 *              cliente -> HMAC(segredo, "ITXS2"||nonce) || desafio[32] aleatório;
 *              servidor -> u32 0 || HMAC(segredo, "ITXS2S"||nonce||desafio). O cliente só manda
 *              pedidos (APDUs, que podem levar o PIN) depois de conferir essa prova.
 *   Destino: só endereços do Tailscale (100.64.0.0/10 e fd7a:115c:a1e0::/48), conferidos
 *   depois de resolver o nome; fora disso a lib nem conecta.
 *   pedido:    u32 tamanho(resto) u32 id u32 op  dados...
 *   resposta:  u32 tamanho(resto) u32 id i32 status dados...
 *   Várias chamadas podem estar em curso ao mesmo tempo (uma por thread do canal); o servidor
 *   atende cada pedido em thread própria, então SCardCancel chega enquanto GetStatusChange espera.
 *   Buffers de saída levam um "modo": 0xFFFFFFFF = SCARD_AUTOALLOCATE, 0xFFFFFFFE = buffer nulo
 *   (só consulta o tamanho), senão a capacidade (em caracteres ou bytes, como na API).
 */
#define _GNU_SOURCE
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <stdarg.h>
#include <pthread.h>
#include <errno.h>
#include <unistd.h>
#include <time.h>
#include <fcntl.h>
#include <poll.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <netdb.h>
#ifdef __ANDROID__
#include <android/log.h>
#endif

/* Tipos idênticos aos do WinPR (winpr/wtypes.h, winpr/smartcard.h) em Linux/Android 64 bits. */
typedef uint32_t DWORD;
typedef int32_t LONG;
typedef uint8_t BYTE;
typedef uint16_t WCHAR;
typedef uintptr_t SCARDCONTEXT;
typedef uintptr_t SCARDHANDLE;
typedef void* HANDLE;
typedef struct
{
	const char* szReader;
	void* pvUserData;
	DWORD dwCurrentState;
	DWORD dwEventState;
	DWORD cbAtr;
	BYTE rgbAtr[36];
} RSTATE_A;
typedef struct
{
	const WCHAR* szReader;
	void* pvUserData;
	DWORD dwCurrentState;
	DWORD dwEventState;
	DWORD cbAtr;
	BYTE rgbAtr[36];
} RSTATE_W;
typedef struct
{
	DWORD dwProtocol;
	DWORD cbPciLength;
} IOREQ;

#define API __attribute__((visibility("default")))

#define S_OK_ 0
#define E_INTERNAL ((LONG)0x80100001)
#define E_INVALID_HANDLE ((LONG)0x80100003)
#define E_INVALID_PARAMETER ((LONG)0x80100004)
#define E_NO_MEMORY ((LONG)0x80100006)
#define E_NO_SERVICE ((LONG)0x8010001D)
#define E_UNSUPPORTED ((LONG)0x80100022)
#define E_COMM ((LONG)0x80100013)
#define AUTOALLOC 0xFFFFFFFFu
#define NULLBUF 0xFFFFFFFEu
#define INFINITO 0xFFFFFFFFu

enum
{
	OP_ESTABLISH = 1,
	OP_RELEASE,
	OP_ISVALID,
	OP_LISTREADERS,
	OP_LISTGROUPS,
	OP_STATUSCHANGE,
	OP_CANCEL,
	OP_CONNECT,
	OP_RECONNECT,
	OP_DISCONNECT,
	OP_BEGINTX,
	OP_ENDTX,
	OP_STATUS,
	OP_TRANSMIT,
	OP_CONTROL,
	OP_GETATTRIB,
	OP_SETATTRIB,
	OP_TRANSMITCOUNT,
	OP_READCACHE,
	OP_WRITECACHE,
	OP_READERICON,
	OP_DEVICETYPEID,
	OP_LOCATECARDS,
	OP_PING
};

/* ------------------------------------------------------------------ log */

static void lg(const char* fmt, ...)
{
	char b[256];
	va_list ap;
	va_start(ap, fmt);
	vsnprintf(b, sizeof(b), fmt, ap);
	va_end(ap);
#ifdef __ANDROID__
	__android_log_print(ANDROID_LOG_INFO, "pocketdeskscard", "%s", b);
#else
	if (getenv("POCKETDESK_SCARD_LOG"))
		fprintf(stderr, "[pocketdeskscard] %s\n", b);
#endif
}

/* ------------------------------------------------------------------ SHA-256 / HMAC */

typedef struct
{
	uint32_t h[8];
	uint64_t len;
	uint8_t buf[64];
	size_t n;
} sha256;

static const uint32_t K256[64] = {
	0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
	0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
	0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
	0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
	0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
	0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
	0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
	0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
};
#define ROR(x, n) (((x) >> (n)) | ((x) << (32 - (n))))

static void sha_block(sha256* s, const uint8_t* p)
{
	uint32_t w[64], a, b, c, d, e, f, g, h;
	for (int i = 0; i < 16; i++)
		w[i] = ((uint32_t)p[4 * i] << 24) | ((uint32_t)p[4 * i + 1] << 16) |
		       ((uint32_t)p[4 * i + 2] << 8) | p[4 * i + 3];
	for (int i = 16; i < 64; i++)
	{
		uint32_t s0 = ROR(w[i - 15], 7) ^ ROR(w[i - 15], 18) ^ (w[i - 15] >> 3);
		uint32_t s1 = ROR(w[i - 2], 17) ^ ROR(w[i - 2], 19) ^ (w[i - 2] >> 10);
		w[i] = w[i - 16] + s0 + w[i - 7] + s1;
	}
	a = s->h[0], b = s->h[1], c = s->h[2], d = s->h[3], e = s->h[4], f = s->h[5], g = s->h[6],
	h = s->h[7];
	for (int i = 0; i < 64; i++)
	{
		uint32_t t1 = h + (ROR(e, 6) ^ ROR(e, 11) ^ ROR(e, 25)) + ((e & f) ^ (~e & g)) + K256[i] + w[i];
		uint32_t t2 = (ROR(a, 2) ^ ROR(a, 13) ^ ROR(a, 22)) + ((a & b) ^ (a & c) ^ (b & c));
		h = g, g = f, f = e, e = d + t1, d = c, c = b, b = a, a = t1 + t2;
	}
	s->h[0] += a, s->h[1] += b, s->h[2] += c, s->h[3] += d, s->h[4] += e, s->h[5] += f,
	    s->h[6] += g, s->h[7] += h;
}

static void sha_init(sha256* s)
{
	static const uint32_t iv[8] = { 0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
		                            0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19 };
	memcpy(s->h, iv, sizeof(iv));
	s->len = 0;
	s->n = 0;
}

static void sha_upd(sha256* s, const void* d, size_t n)
{
	const uint8_t* p = d;
	s->len += n;
	while (n--)
	{
		s->buf[s->n++] = *p++;
		if (s->n == 64)
		{
			sha_block(s, s->buf);
			s->n = 0;
		}
	}
}

static void sha_fim(sha256* s, uint8_t out[32])
{
	uint64_t bits = s->len * 8;
	uint8_t pad = 0x80, z = 0;
	sha_upd(s, &pad, 1);
	while (s->n != 56)
		sha_upd(s, &z, 1);
	for (int i = 7; i >= 0; i--)
	{
		uint8_t b = (uint8_t)(bits >> (8 * i));
		sha_upd(s, &b, 1);
	}
	for (int i = 0; i < 8; i++)
	{
		out[4 * i] = (uint8_t)(s->h[i] >> 24);
		out[4 * i + 1] = (uint8_t)(s->h[i] >> 16);
		out[4 * i + 2] = (uint8_t)(s->h[i] >> 8);
		out[4 * i + 3] = (uint8_t)s->h[i];
	}
}

static void hmac256(const uint8_t* key, size_t klen, const uint8_t* msg, size_t mlen,
                    uint8_t out[32])
{
	uint8_t k[64] = { 0 }, ip[64], op[64], in[32];
	sha256 s;
	if (klen > 64)
	{
		sha_init(&s);
		sha_upd(&s, key, klen);
		sha_fim(&s, k);
	}
	else
		memcpy(k, key, klen);
	for (int i = 0; i < 64; i++)
		ip[i] = k[i] ^ 0x36, op[i] = k[i] ^ 0x5c;
	sha_init(&s);
	sha_upd(&s, ip, 64);
	sha_upd(&s, msg, mlen);
	sha_fim(&s, in);
	sha_init(&s);
	sha_upd(&s, op, 64);
	sha_upd(&s, in, 32);
	sha_fim(&s, out);
}

/* ------------------------------------------------------------------ buffers */

typedef struct
{
	uint8_t* p;
	size_t n, cap;
	int err;
} wbuf;

static void w_raw(wbuf* b, const void* d, size_t n)
{
	if (b->err)
		return;
	if (b->n + n > b->cap)
	{
		size_t c = b->cap ? b->cap * 2 : 256;
		while (c < b->n + n)
			c *= 2;
		uint8_t* q = realloc(b->p, c);
		if (!q)
		{
			b->err = 1;
			return;
		}
		b->p = q;
		b->cap = c;
	}
	if (n)
		memcpy(b->p + b->n, d, n);
	b->n += n;
}
static void w_u32(wbuf* b, uint32_t v)
{
	uint8_t t[4] = { (uint8_t)v, (uint8_t)(v >> 8), (uint8_t)(v >> 16), (uint8_t)(v >> 24) };
	w_raw(b, t, 4);
}
static void w_u64(wbuf* b, uint64_t v)
{
	w_u32(b, (uint32_t)v);
	w_u32(b, (uint32_t)(v >> 32));
}
/* bytes com tamanho; NULL vira 0xFFFFFFFF */
static void w_bytes(wbuf* b, const void* d, size_t n)
{
	if (!d)
	{
		w_u32(b, 0xFFFFFFFFu);
		return;
	}
	w_u32(b, (uint32_t)n);
	w_raw(b, d, n);
}

typedef struct
{
	const uint8_t* p;
	size_t n, off;
	int err;
} rbuf;

static uint32_t r_u32(rbuf* r)
{
	if (r->err || r->off + 4 > r->n)
	{
		r->err = 1;
		return 0;
	}
	const uint8_t* q = r->p + r->off;
	r->off += 4;
	return (uint32_t)q[0] | ((uint32_t)q[1] << 8) | ((uint32_t)q[2] << 16) | ((uint32_t)q[3] << 24);
}
static uint64_t r_u64(rbuf* r)
{
	uint64_t lo = r_u32(r);
	uint64_t hi = r_u32(r);
	return lo | (hi << 32);
}
/* devolve ponteiro para dentro do buffer; *n = tamanho; NULL se nulo */
static const uint8_t* r_bytes(rbuf* r, uint32_t* n)
{
	uint32_t len = r_u32(r);
	*n = 0;
	if (r->err || len == 0xFFFFFFFFu)
		return NULL;
	if (r->off + len > r->n)
	{
		r->err = 1;
		return NULL;
	}
	const uint8_t* q = r->p + r->off;
	r->off += len;
	*n = len;
	return q;
}

/* tamanhos em bytes (com o(s) terminador(es)) de strings e multi-strings */
static size_t len_a(const char* s)
{
	return s ? strlen(s) + 1 : 0;
}
static size_t len_w(const WCHAR* s)
{
	size_t i = 0;
	if (!s)
		return 0;
	while (s[i])
		i++;
	return (i + 1) * 2;
}
static size_t len_msz_a(const char* s)
{
	size_t i = 0;
	if (!s)
		return 0;
	while (s[i] || s[i + 1])
		i++;
	return i + 2;
}
static size_t len_msz_w(const WCHAR* s)
{
	size_t i = 0;
	if (!s)
		return 0;
	while (s[i] || s[i + 1])
		i++;
	return (i + 2) * 2;
}

/* ------------------------------------------------------------------ conexão */

typedef struct pend
{
	uint32_t id;
	int done;
	LONG st;
	uint8_t* resp;
	size_t n;
	struct pend* next;
} pend;

static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_cv = PTHREAD_COND_INITIALIZER;
static pthread_mutex_t g_wmu = PTHREAD_MUTEX_INITIALIZER;
static int g_fd = -1;
static uint32_t g_nextid = 1;
static pend* g_pend = NULL;
static uint64_t g_falhou_ate = 0;
static char g_host_conectado[256];

static uint64_t agora_ms(void)
{
	struct timespec t;
	clock_gettime(CLOCK_MONOTONIC, &t);
	return (uint64_t)t.tv_sec * 1000 + (uint64_t)t.tv_nsec / 1000000;
}

static int ler_tudo(int fd, void* d, size_t n)
{
	uint8_t* p = d;
	while (n)
	{
		ssize_t r = recv(fd, p, n, 0);
		if (r < 0 && errno == EINTR)
			continue;
		if (r <= 0)
			return -1;
		p += r;
		n -= (size_t)r;
	}
	return 0;
}

static int escrever_tudo(int fd, const void* d, size_t n)
{
	const uint8_t* p = d;
	while (n)
	{
		ssize_t r = send(fd, p, n, MSG_NOSIGNAL);
		if (r < 0 && errno == EINTR)
			continue;
		if (r <= 0)
			return -1;
		p += r;
		n -= (size_t)r;
	}
	return 0;
}

static int hexval(char c)
{
	if (c >= '0' && c <= '9')
		return c - '0';
	if (c >= 'a' && c <= 'f')
		return c - 'a' + 10;
	if (c >= 'A' && c <= 'F')
		return c - 'A' + 10;
	return -1;
}

static void* leitor(void* arg);

/* Endereço do Tailscale: 100.64.0.0/10 (IPv4) ou fd7a:115c:a1e0::/48 (IPv6). O PIN passa pelos
 * APDUs: a lib nunca fala com destino fora da rede do Tailscale, mesmo que o nome resolva lá. */
static int eh_tailscale(const struct sockaddr* sa)
{
	if (sa->sa_family == AF_INET)
	{
		const uint8_t* b = (const uint8_t*)&((const struct sockaddr_in*)sa)->sin_addr;
		return b[0] == 100 && (b[1] & 0xC0) == 64;
	}
	if (sa->sa_family == AF_INET6)
	{
		static const uint8_t pre[6] = { 0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0 };
		return memcmp(&((const struct sockaddr_in6*)sa)->sin6_addr, pre, 6) == 0;
	}
	return 0;
}

static int aleatorio(uint8_t* d, size_t n)
{
	int fd = open("/dev/urandom", O_RDONLY | O_CLOEXEC);
	if (fd < 0)
		return -1;
	int r = 0;
	while (n && r == 0)
	{
		ssize_t k = read(fd, d, n);
		if (k < 0 && errno == EINTR)
			continue;
		if (k <= 0)
			r = -1;
		else
			d += k, n -= (size_t)k;
	}
	close(fd);
	return r;
}

/* Abre a conexão e faz o handshake. Chamado com g_mu travado. */
static int conectar_locked(void)
{
	const char* host = getenv("POCKETDESK_SCARD_HOST");
	const char* porta = getenv("POCKETDESK_SCARD_PORT");
	const char* seg = getenv("POCKETDESK_SCARD_SEGREDO");
	uint8_t chave[64];
	size_t klen = 0;

	if (!host || !*host || !seg)
	{
		lg("sem POCKETDESK_SCARD_HOST/SEGREDO");
		return -1;
	}
	for (size_t i = 0; seg[i] && seg[i + 1] && klen < sizeof(chave); i += 2)
	{
		int a = hexval(seg[i]), b = hexval(seg[i + 1]);
		if (a < 0 || b < 0)
			break;
		chave[klen++] = (uint8_t)(a * 16 + b);
	}
	if (klen < 16)
	{
		lg("segredo invalido");
		return -1;
	}
	if (!porta || !*porta)
		porta = "43893";

	struct addrinfo hints = { 0 }, *res = NULL;
	hints.ai_family = AF_UNSPEC;
	hints.ai_socktype = SOCK_STREAM;
	if (getaddrinfo(host, porta, &hints, &res) != 0 || !res)
	{
		lg("endereco invalido: %s", host);
		return -1;
	}
	int fd = -1;
	for (struct addrinfo* ai = res; ai; ai = ai->ai_next)
	{
		if (!eh_tailscale(ai->ai_addr))
		{
			lg("destino fora do Tailscale recusado: %s", host);
			continue;
		}
		fd = socket(ai->ai_family, ai->ai_socktype | SOCK_CLOEXEC, ai->ai_protocol);
		if (fd < 0)
			continue;
		/* connect com prazo de 3 s */
		int fl = fcntl(fd, F_GETFL, 0);
		fcntl(fd, F_SETFL, fl | O_NONBLOCK);
		int r = connect(fd, ai->ai_addr, ai->ai_addrlen);
		if (r < 0 && errno == EINPROGRESS)
		{
			struct pollfd pf = { fd, POLLOUT, 0 };
			r = -1;
			if (poll(&pf, 1, 3000) == 1)
			{
				int e = 0;
				socklen_t el = sizeof(e);
				getsockopt(fd, SOL_SOCKET, SO_ERROR, &e, &el);
				if (e == 0)
					r = 0;
			}
		}
		if (r == 0)
		{
			fcntl(fd, F_SETFL, fl);
			break;
		}
		close(fd);
		fd = -1;
	}
	freeaddrinfo(res);
	if (fd < 0)
	{
		lg("servico inacessivel em %s:%s", host, porta);
		return -1;
	}

	int um = 1;
	setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &um, sizeof(um));
	setsockopt(fd, SOL_SOCKET, SO_KEEPALIVE, &um, sizeof(um));
	int idle = 15, intvl = 5, cnt = 4;
	setsockopt(fd, IPPROTO_TCP, TCP_KEEPIDLE, &idle, sizeof(idle));
	setsockopt(fd, IPPROTO_TCP, TCP_KEEPINTVL, &intvl, sizeof(intvl));
	setsockopt(fd, IPPROTO_TCP, TCP_KEEPCNT, &cnt, sizeof(cnt));
	struct timeval tv = { 5, 0 };
	setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

	uint8_t hello[40];
	if (ler_tudo(fd, hello, sizeof(hello)) || memcmp(hello, "ITXS", 4) != 0 || hello[4] != 1)
	{
		lg("handshake: resposta inesperada");
		close(fd);
		return -1;
	}
	/* v2: prova que conhece o segredo e desafia o serviço a provar também. */
	uint8_t msg[5 + 32], envio[64], prova_esperada[32];
	uint8_t msgs[6 + 32 + 32];
	memcpy(msg, "ITXS2", 5);
	memcpy(msg + 5, hello + 8, 32);
	hmac256(chave, klen, msg, sizeof(msg), envio);
	if (aleatorio(envio + 32, 32))
	{
		memset(chave, 0, sizeof(chave));
		lg("sem fonte aleatoria");
		close(fd);
		return -1;
	}
	memcpy(msgs, "ITXS2S", 6);
	memcpy(msgs + 6, hello + 8, 32);
	memcpy(msgs + 38, envio + 32, 32);
	hmac256(chave, klen, msgs, sizeof(msgs), prova_esperada);
	memset(chave, 0, sizeof(chave));
	uint8_t resp[4 + 32];
	if (escrever_tudo(fd, envio, sizeof(envio)) || ler_tudo(fd, resp, sizeof(resp)) ||
	    resp[0] | resp[1] | resp[2] | resp[3])
	{
		lg("handshake recusado (segredo? servico antigo?)");
		close(fd);
		return -1;
	}
	uint8_t dif = 0;
	for (int i = 0; i < 32; i++)
		dif |= resp[4 + i] ^ prova_esperada[i];
	if (dif)
	{
		lg("servico nao provou o segredo: recusado");
		close(fd);
		return -1;
	}
	struct timeval zero = { 0, 0 };
	setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &zero, sizeof(zero));

	pthread_t th;
	pthread_attr_t at;
	pthread_attr_init(&at);
	pthread_attr_setdetachstate(&at, PTHREAD_CREATE_DETACHED);
	if (pthread_create(&th, &at, leitor, (void*)(intptr_t)fd) != 0)
	{
		pthread_attr_destroy(&at);
		close(fd);
		return -1;
	}
	pthread_attr_destroy(&at);
	g_fd = fd;
	snprintf(g_host_conectado, sizeof(g_host_conectado), "%s", host);
	lg("conectado a %s:%s", host, porta);
	return 0;
}

/* Thread que lê as respostas e entrega a quem pediu. É a única que fecha o socket. */
static void* leitor(void* arg)
{
	int fd = (int)(intptr_t)arg;
	for (;;)
	{
		uint8_t h[12];
		if (ler_tudo(fd, h, 4))
			break;
		uint32_t len = h[0] | (h[1] << 8) | (h[2] << 16) | ((uint32_t)h[3] << 24);
		if (len < 8 || len > (8u << 20))
			break;
		if (ler_tudo(fd, h + 4, 8))
			break;
		uint32_t id = h[4] | (h[5] << 8) | (h[6] << 16) | ((uint32_t)h[7] << 24);
		LONG st = (LONG)(h[8] | (h[9] << 8) | (h[10] << 16) | ((uint32_t)h[11] << 24));
		size_t n = len - 8;
		uint8_t* d = malloc(n ? n : 1);
		if (!d || (n && ler_tudo(fd, d, n)))
		{
			free(d);
			break;
		}
		pthread_mutex_lock(&g_mu);
		pend* p = g_pend;
		while (p && p->id != id)
			p = p->next;
		if (p && !p->done)
		{
			p->done = 1;
			p->st = st;
			p->resp = d;
			p->n = n;
			d = NULL;
			pthread_cond_broadcast(&g_cv);
		}
		pthread_mutex_unlock(&g_mu);
		free(d);
	}
	pthread_mutex_lock(&g_mu);
	if (g_fd == fd)
		g_fd = -1;
	for (pend* p = g_pend; p; p = p->next)
		if (!p->done)
		{
			p->done = 1;
			p->st = E_NO_SERVICE;
		}
	pthread_cond_broadcast(&g_cv);
	pthread_mutex_unlock(&g_mu);
	close(fd);
	lg("conexao encerrada");
	return NULL;
}

/*
 * Faz uma chamada: envia o pedido e espera a resposta. *resp (malloc) e *n recebem os dados.
 * espera_ms = 0: sem prazo (só a queda da conexão encerra).
 */
static LONG chamar(uint32_t op, wbuf* req, uint8_t** resp, size_t* n, uint32_t espera_ms)
{
	*resp = NULL;
	*n = 0;
	if (req->err)
	{
		free(req->p);
		return E_NO_MEMORY;
	}
	pend p = { 0 };
	pthread_mutex_lock(&g_mu);
	{
		/* o app passou a outro computador: a conexão antiga não serve (o leitor a fecha) */
		const char* host = getenv("POCKETDESK_SCARD_HOST");
		if (g_fd >= 0 && host && strcmp(host, g_host_conectado) != 0)
		{
			shutdown(g_fd, SHUT_RDWR);
			pthread_mutex_unlock(&g_mu);
			free(req->p);
			return E_NO_SERVICE;
		}
	}
	if (g_fd < 0)
	{
		const char* host = getenv("POCKETDESK_SCARD_HOST");
		/* trocou de computador: não usar a janela de falha do anterior */
		if (host && strcmp(host, g_host_conectado) != 0)
			g_falhou_ate = 0;
		if (agora_ms() < g_falhou_ate || conectar_locked() != 0)
		{
			if (agora_ms() >= g_falhou_ate)
				g_falhou_ate = agora_ms() + 3000;
			pthread_mutex_unlock(&g_mu);
			free(req->p);
			return E_NO_SERVICE;
		}
	}
	int fd = g_fd;
	p.id = g_nextid++;
	if (g_nextid == 0)
		g_nextid = 1;
	p.next = g_pend;
	g_pend = &p;
	pthread_mutex_unlock(&g_mu);

	/* quadro: tamanho, id, op, dados */
	uint8_t h[12];
	uint32_t len = (uint32_t)(8 + req->n);
	uint32_t v[3] = { len, p.id, op };
	for (int i = 0; i < 3; i++)
		for (int j = 0; j < 4; j++)
			h[4 * i + j] = (uint8_t)(v[i] >> (8 * j));
	pthread_mutex_lock(&g_wmu);
	int falha = escrever_tudo(fd, h, 12) || (req->n && escrever_tudo(fd, req->p, req->n));
	pthread_mutex_unlock(&g_wmu);
	free(req->p);
	if (falha)
		shutdown(fd, SHUT_RDWR); /* o leitor percebe, fecha e falha os pendentes */

	pthread_mutex_lock(&g_mu);
	struct timespec lim;
	if (espera_ms)
	{
		clock_gettime(CLOCK_REALTIME, &lim);
		lim.tv_sec += espera_ms / 1000;
		lim.tv_nsec += (long)(espera_ms % 1000) * 1000000;
		if (lim.tv_nsec >= 1000000000)
			lim.tv_sec++, lim.tv_nsec -= 1000000000;
	}
	while (!p.done)
	{
		if (espera_ms)
		{
			if (pthread_cond_timedwait(&g_cv, &g_mu, &lim) == ETIMEDOUT && !p.done)
			{
				/* sem resposta: a conexão está pendurada; derrubar para não travar tudo */
				lg("sem resposta (op %u); reconectando", op);
				shutdown(fd, SHUT_RDWR);
				espera_ms = 0;
			}
		}
		else
			pthread_cond_wait(&g_cv, &g_mu);
	}
	pend** pp = &g_pend;
	while (*pp && *pp != &p)
		pp = &(*pp)->next;
	if (*pp)
		*pp = p.next;
	pthread_mutex_unlock(&g_mu);
	*resp = p.resp;
	*n = p.n;
	return p.st;
}

#define ESPERA_PADRAO 90000u

/* ------------------------------------------------------------------ buffers de saída */

static uint32_t modo_saida(const void* buf, const DWORD* pcb)
{
	if (!pcb)
		return NULLBUF;
	if (!buf)
		return NULLBUF;
	return *pcb; /* AUTOALLOC ou capacidade */
}

/* Lê da resposta "u32 tamanho, bytes dados" e entrega conforme o modo pedido. */
static LONG entregar_saida(rbuf* r, LONG st, uint32_t modo, void* buf, DWORD* pcb, size_t unidade)
{
	uint32_t cb = r_u32(r);
	uint32_t n = 0;
	const uint8_t* d = r_bytes(r, &n);
	if (r->err)
		return E_COMM;
	if (pcb)
		*pcb = cb;
	if (st != S_OK_ || !buf || !pcb)
		return st;
	if (modo == AUTOALLOC)
	{
		uint8_t* m = malloc(n ? n : unidade);
		if (!m)
			return E_NO_MEMORY;
		if (n)
			memcpy(m, d, n);
		else
			memset(m, 0, unidade);
		*(void**)buf = m;
	}
	else if (d && n)
	{
		size_t cap = (size_t)modo * unidade;
		memcpy(buf, d, n < cap ? n : cap);
	}
	return st;
}

/* ------------------------------------------------------------------ API */

API LONG SCardEstablishContext(DWORD dwScope, const void* r1, const void* r2,
                               SCARDCONTEXT* phContext)
{
	(void)r1;
	(void)r2;
	if (!phContext)
		return E_INVALID_PARAMETER;
	wbuf b = { 0 };
	w_u32(&b, dwScope);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_ESTABLISH, &b, &resp, &n, ESPERA_PADRAO);
	if (st == S_OK_)
	{
		rbuf r = { resp, n, 0, 0 };
		*phContext = (SCARDCONTEXT)r_u64(&r);
		if (r.err)
			st = E_COMM;
	}
	free(resp);
	return st;
}

static LONG simples_u64(uint32_t op, uint64_t h, int tem_u32, uint32_t v, uint32_t espera)
{
	wbuf b = { 0 };
	w_u64(&b, h);
	if (tem_u32)
		w_u32(&b, v);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(op, &b, &resp, &n, espera);
	free(resp);
	return st;
}

API LONG SCardReleaseContext(SCARDCONTEXT h)
{
	return simples_u64(OP_RELEASE, h, 0, 0, ESPERA_PADRAO);
}
API LONG SCardIsValidContext(SCARDCONTEXT h)
{
	return simples_u64(OP_ISVALID, h, 0, 0, ESPERA_PADRAO);
}
API LONG SCardCancel(SCARDCONTEXT h)
{
	return simples_u64(OP_CANCEL, h, 0, 0, ESPERA_PADRAO);
}
API LONG SCardDisconnect(SCARDHANDLE h, DWORD disp)
{
	return simples_u64(OP_DISCONNECT, h, 1, disp, ESPERA_PADRAO);
}
API LONG SCardBeginTransaction(SCARDHANDLE h)
{
	/* pode esperar outro processo largar o cartão: sem prazo (a queda da conexão encerra) */
	return simples_u64(OP_BEGINTX, h, 0, 0, 0);
}
API LONG SCardEndTransaction(SCARDHANDLE h, DWORD disp)
{
	return simples_u64(OP_ENDTX, h, 1, disp, ESPERA_PADRAO);
}
API LONG SCardCancelTransaction(SCARDHANDLE h)
{
	(void)h;
	return E_UNSUPPORTED;
}

static LONG listar(uint32_t op, SCARDCONTEXT h, int wide, const void* grupos, size_t glen,
                   int com_grupos, void* msz, DWORD* pcch)
{
	wbuf b = { 0 };
	uint32_t modo = modo_saida(msz, pcch);
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	if (com_grupos)
		w_bytes(&b, grupos, glen);
	w_u32(&b, modo);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(op, &b, &resp, &n, ESPERA_PADRAO);
	if (resp && n)
	{
		rbuf r = { resp, n, 0, 0 };
		st = entregar_saida(&r, st, modo, msz, pcch, wide ? 2 : 1);
	}
	free(resp);
	return st;
}

API LONG SCardListReadersA(SCARDCONTEXT h, const char* mszGroups, char* mszReaders, DWORD* pcch)
{
	return listar(OP_LISTREADERS, h, 0, mszGroups, len_msz_a(mszGroups), 1, mszReaders, pcch);
}
API LONG SCardListReadersW(SCARDCONTEXT h, const WCHAR* mszGroups, WCHAR* mszReaders, DWORD* pcch)
{
	return listar(OP_LISTREADERS, h, 1, mszGroups, len_msz_w(mszGroups), 1, mszReaders, pcch);
}
API LONG SCardListReaderGroupsA(SCARDCONTEXT h, char* msz, DWORD* pcch)
{
	return listar(OP_LISTGROUPS, h, 0, NULL, 0, 0, msz, pcch);
}
API LONG SCardListReaderGroupsW(SCARDCONTEXT h, WCHAR* msz, DWORD* pcch)
{
	return listar(OP_LISTGROUPS, h, 1, NULL, 0, 0, msz, pcch);
}

/* Estados de leitor: igual para A e W, muda só a string. */
static void w_estados(wbuf* b, int wide, const void* rs, DWORD n)
{
	w_u32(b, n);
	for (DWORD i = 0; i < n; i++)
	{
		if (wide)
		{
			const RSTATE_W* s = (const RSTATE_W*)rs + i;
			w_bytes(b, s->szReader, len_w(s->szReader));
			w_u32(b, s->dwCurrentState);
			w_u32(b, s->dwEventState);
			w_u32(b, s->cbAtr);
			w_raw(b, s->rgbAtr, 36);
		}
		else
		{
			const RSTATE_A* s = (const RSTATE_A*)rs + i;
			w_bytes(b, s->szReader, len_a(s->szReader));
			w_u32(b, s->dwCurrentState);
			w_u32(b, s->dwEventState);
			w_u32(b, s->cbAtr);
			w_raw(b, s->rgbAtr, 36);
		}
	}
}

static LONG r_estados(rbuf* r, int wide, void* rs, DWORD n)
{
	uint32_t m = r_u32(r);
	if (r->err || m != n)
		return E_COMM;
	for (DWORD i = 0; i < n; i++)
	{
		uint32_t ev = r_u32(r), cb = r_u32(r);
		if (r->err || r->off + 36 > r->n)
			return E_COMM;
		const uint8_t* atr = r->p + r->off;
		r->off += 36;
		if (cb > 36)
			cb = 36;
		if (wide)
		{
			RSTATE_W* s = (RSTATE_W*)rs + i;
			s->dwEventState = ev;
			s->cbAtr = cb;
			memcpy(s->rgbAtr, atr, 36);
		}
		else
		{
			RSTATE_A* s = (RSTATE_A*)rs + i;
			s->dwEventState = ev;
			s->cbAtr = cb;
			memcpy(s->rgbAtr, atr, 36);
		}
	}
	return S_OK_;
}

static LONG status_change(SCARDCONTEXT h, int wide, DWORD timeout, void* rs, DWORD n)
{
	if (n && !rs)
		return E_INVALID_PARAMETER;
	wbuf b = { 0 };
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	w_u32(&b, timeout);
	w_estados(&b, wide, rs, n);
	uint8_t* resp;
	size_t len;
	uint32_t espera = timeout == INFINITO ? 0 : (timeout > 0xFFFFFFFFu - ESPERA_PADRAO ? 0 : timeout + ESPERA_PADRAO);
	LONG st = chamar(OP_STATUSCHANGE, &b, &resp, &len, espera);
	if (resp && len)
	{
		rbuf r = { resp, len, 0, 0 };
		LONG e = r_estados(&r, wide, rs, n);
		if (e != S_OK_ && st == S_OK_)
			st = e;
	}
	free(resp);
	return st;
}

API LONG SCardGetStatusChangeA(SCARDCONTEXT h, DWORD t, RSTATE_A* rs, DWORD n)
{
	return status_change(h, 0, t, rs, n);
}
API LONG SCardGetStatusChangeW(SCARDCONTEXT h, DWORD t, RSTATE_W* rs, DWORD n)
{
	return status_change(h, 1, t, rs, n);
}

static LONG localizar(SCARDCONTEXT h, int wide, const void* cards, size_t clen, void* rs, DWORD n)
{
	if (n && !rs)
		return E_INVALID_PARAMETER;
	wbuf b = { 0 };
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	w_bytes(&b, cards, clen);
	w_estados(&b, wide, rs, n);
	uint8_t* resp;
	size_t len;
	LONG st = chamar(OP_LOCATECARDS, &b, &resp, &len, ESPERA_PADRAO);
	if (resp && len)
	{
		rbuf r = { resp, len, 0, 0 };
		LONG e = r_estados(&r, wide, rs, n);
		if (e != S_OK_ && st == S_OK_)
			st = e;
	}
	free(resp);
	return st;
}
API LONG SCardLocateCardsA(SCARDCONTEXT h, const char* msz, RSTATE_A* rs, DWORD n)
{
	return localizar(h, 0, msz, len_msz_a(msz), rs, n);
}
API LONG SCardLocateCardsW(SCARDCONTEXT h, const WCHAR* msz, RSTATE_W* rs, DWORD n)
{
	return localizar(h, 1, msz, len_msz_w(msz), rs, n);
}

static LONG conectar_cartao(SCARDCONTEXT h, int wide, const void* leitor_, size_t llen, DWORD share,
                            DWORD pref, SCARDHANDLE* ph, DWORD* pproto)
{
	if (!ph || !leitor_)
		return E_INVALID_PARAMETER;
	wbuf b = { 0 };
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	w_bytes(&b, leitor_, llen);
	w_u32(&b, share);
	w_u32(&b, pref);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_CONNECT, &b, &resp, &n, ESPERA_PADRAO);
	if (st == S_OK_)
	{
		rbuf r = { resp, n, 0, 0 };
		uint64_t hc = r_u64(&r);
		uint32_t pr = r_u32(&r);
		if (r.err)
			st = E_COMM;
		else
		{
			*ph = (SCARDHANDLE)hc;
			if (pproto)
				*pproto = pr;
		}
	}
	free(resp);
	return st;
}
API LONG SCardConnectA(SCARDCONTEXT h, const char* rd, DWORD share, DWORD pref, SCARDHANDLE* ph,
                       DWORD* pp)
{
	return conectar_cartao(h, 0, rd, len_a(rd), share, pref, ph, pp);
}
API LONG SCardConnectW(SCARDCONTEXT h, const WCHAR* rd, DWORD share, DWORD pref, SCARDHANDLE* ph,
                       DWORD* pp)
{
	return conectar_cartao(h, 1, rd, len_w(rd), share, pref, ph, pp);
}

API LONG SCardReconnect(SCARDHANDLE h, DWORD share, DWORD pref, DWORD init, DWORD* pproto)
{
	wbuf b = { 0 };
	w_u64(&b, h);
	w_u32(&b, share);
	w_u32(&b, pref);
	w_u32(&b, init);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_RECONNECT, &b, &resp, &n, ESPERA_PADRAO);
	if (st == S_OK_ && pproto)
	{
		rbuf r = { resp, n, 0, 0 };
		*pproto = r_u32(&r);
		if (r.err)
			st = E_COMM;
	}
	free(resp);
	return st;
}

static LONG status_(SCARDHANDLE h, int wide, void* nomes, DWORD* pcch, DWORD* pstate, DWORD* pproto,
                    BYTE* atr, DWORD* pcbatr)
{
	wbuf b = { 0 };
	uint32_t mn = modo_saida(nomes, pcch), ma = modo_saida(atr, pcbatr);
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	w_u32(&b, mn);
	w_u32(&b, ma);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_STATUS, &b, &resp, &n, ESPERA_PADRAO);
	if (resp && n)
	{
		rbuf r = { resp, n, 0, 0 };
		uint32_t s = r_u32(&r), p = r_u32(&r);
		if (st == S_OK_)
		{
			if (pstate)
				*pstate = s;
			if (pproto)
				*pproto = p;
		}
		LONG e = entregar_saida(&r, st, mn, nomes, pcch, wide ? 2 : 1);
		LONG e2 = entregar_saida(&r, st, ma, atr, pcbatr, 1);
		if (st == S_OK_)
			st = e != S_OK_ ? e : e2;
	}
	free(resp);
	return st;
}
API LONG SCardStatusA(SCARDHANDLE h, char* nomes, DWORD* pcch, DWORD* ps, DWORD* pp, BYTE* atr,
                      DWORD* pcb)
{
	return status_(h, 0, nomes, pcch, ps, pp, atr, pcb);
}
API LONG SCardStatusW(SCARDHANDLE h, WCHAR* nomes, DWORD* pcch, DWORD* ps, DWORD* pp, BYTE* atr,
                      DWORD* pcb)
{
	return status_(h, 1, nomes, pcch, ps, pp, atr, pcb);
}
API LONG SCardState(SCARDHANDLE h, DWORD* ps, DWORD* pp, BYTE* atr, DWORD* pcb)
{
	return status_(h, 1, NULL, NULL, ps, pp, atr, pcb);
}

API LONG SCardTransmit(SCARDHANDLE h, const IOREQ* send_pci, const BYTE* sbuf, DWORD slen,
                       IOREQ* recv_pci, BYTE* rbuf_, DWORD* pcbrecv)
{
	if (!pcbrecv)
		return E_INVALID_PARAMETER;
	uint32_t modo = rbuf_ ? *pcbrecv : NULLBUF;
	if (modo == AUTOALLOC)
		return E_INVALID_PARAMETER;
	wbuf b = { 0 };
	w_u64(&b, h);
	if (send_pci)
	{
		size_t extra = send_pci->cbPciLength > sizeof(IOREQ) ? send_pci->cbPciLength - sizeof(IOREQ) : 0;
		w_u32(&b, 1);
		w_u32(&b, send_pci->dwProtocol);
		w_bytes(&b, (const uint8_t*)(send_pci + 1), extra);
	}
	else
		w_u32(&b, 0);
	w_bytes(&b, sbuf, sbuf ? slen : 0);
	if (recv_pci)
	{
		size_t extra = recv_pci->cbPciLength > sizeof(IOREQ) ? recv_pci->cbPciLength - sizeof(IOREQ) : 0;
		w_u32(&b, 1);
		w_u32(&b, recv_pci->dwProtocol);
		w_bytes(&b, (const uint8_t*)(recv_pci + 1), extra);
	}
	else
		w_u32(&b, 0);
	w_u32(&b, modo);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_TRANSMIT, &b, &resp, &n, ESPERA_PADRAO);
	if (resp && n)
	{
		rbuf r = { resp, n, 0, 0 };
		LONG e = entregar_saida(&r, st, modo, rbuf_, pcbrecv, 1);
		if (recv_pci && st == S_OK_)
		{
			uint32_t proto = r_u32(&r), xl = 0;
			const uint8_t* x = r_bytes(&r, &xl);
			if (!r.err)
			{
				size_t cap = recv_pci->cbPciLength > sizeof(IOREQ) ? recv_pci->cbPciLength - sizeof(IOREQ) : 0;
				recv_pci->dwProtocol = proto;
				if (x && xl)
					memcpy(recv_pci + 1, x, xl < cap ? xl : cap);
			}
		}
		if (st == S_OK_)
			st = e;
	}
	free(resp);
	return st;
}

API LONG SCardGetTransmitCount(SCARDHANDLE h, DWORD* pc)
{
	wbuf b = { 0 };
	w_u64(&b, h);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_TRANSMITCOUNT, &b, &resp, &n, ESPERA_PADRAO);
	if (st == S_OK_ && pc)
	{
		rbuf r = { resp, n, 0, 0 };
		*pc = r_u32(&r);
		if (r.err)
			st = E_COMM;
	}
	free(resp);
	return st;
}

API LONG SCardControl(SCARDHANDLE h, DWORD code, const void* in, DWORD cbin, void* out, DWORD cbout,
                      DWORD* pret)
{
	wbuf b = { 0 };
	w_u64(&b, h);
	w_u32(&b, code);
	w_bytes(&b, in, in ? cbin : 0);
	w_u32(&b, out ? cbout : NULLBUF);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_CONTROL, &b, &resp, &n, ESPERA_PADRAO);
	if (resp && n)
	{
		DWORD cb = cbout;
		rbuf r = { resp, n, 0, 0 };
		LONG e = entregar_saida(&r, st, out ? cbout : NULLBUF, out, &cb, 1);
		if (pret)
			*pret = cb;
		if (st == S_OK_)
			st = e;
	}
	free(resp);
	return st;
}

API LONG SCardGetAttrib(SCARDHANDLE h, DWORD attr, BYTE* pb, DWORD* pcb)
{
	wbuf b = { 0 };
	uint32_t modo = modo_saida(pb, pcb);
	w_u64(&b, h);
	w_u32(&b, attr);
	w_u32(&b, modo);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_GETATTRIB, &b, &resp, &n, ESPERA_PADRAO);
	if (resp && n)
	{
		rbuf r = { resp, n, 0, 0 };
		st = entregar_saida(&r, st, modo, pb, pcb, 1);
	}
	free(resp);
	return st;
}

API LONG SCardSetAttrib(SCARDHANDLE h, DWORD attr, const BYTE* pb, DWORD cb)
{
	wbuf b = { 0 };
	w_u64(&b, h);
	w_u32(&b, attr);
	w_bytes(&b, pb, pb ? cb : 0);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_SETATTRIB, &b, &resp, &n, ESPERA_PADRAO);
	free(resp);
	return st;
}

static LONG ler_cache(SCARDCONTEXT h, int wide, const void* uuid, DWORD fresh, const void* nome,
                      size_t nlen, BYTE* data, DWORD* pcb)
{
	if (!uuid || !nome || !pcb)
		return E_INVALID_PARAMETER;
	wbuf b = { 0 };
	uint32_t modo = modo_saida(data, pcb);
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	w_raw(&b, uuid, 16);
	w_u32(&b, fresh);
	w_bytes(&b, nome, nlen);
	w_u32(&b, modo);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_READCACHE, &b, &resp, &n, ESPERA_PADRAO);
	if (resp && n)
	{
		rbuf r = { resp, n, 0, 0 };
		st = entregar_saida(&r, st, modo, data, pcb, 1);
	}
	free(resp);
	return st;
}
API LONG SCardReadCacheA(SCARDCONTEXT h, void* uuid, DWORD fresh, char* nome, BYTE* d, DWORD* pcb)
{
	return ler_cache(h, 0, uuid, fresh, nome, len_a(nome), d, pcb);
}
API LONG SCardReadCacheW(SCARDCONTEXT h, void* uuid, DWORD fresh, WCHAR* nome, BYTE* d, DWORD* pcb)
{
	return ler_cache(h, 1, uuid, fresh, nome, len_w(nome), d, pcb);
}

static LONG gravar_cache(SCARDCONTEXT h, int wide, const void* uuid, DWORD fresh, const void* nome,
                         size_t nlen, const BYTE* data, DWORD cb)
{
	if (!uuid || !nome)
		return E_INVALID_PARAMETER;
	wbuf b = { 0 };
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	w_raw(&b, uuid, 16);
	w_u32(&b, fresh);
	w_bytes(&b, nome, nlen);
	w_bytes(&b, data, data ? cb : 0);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_WRITECACHE, &b, &resp, &n, ESPERA_PADRAO);
	free(resp);
	return st;
}
API LONG SCardWriteCacheA(SCARDCONTEXT h, void* uuid, DWORD fresh, char* nome, BYTE* d, DWORD cb)
{
	return gravar_cache(h, 0, uuid, fresh, nome, len_a(nome), d, cb);
}
API LONG SCardWriteCacheW(SCARDCONTEXT h, void* uuid, DWORD fresh, WCHAR* nome, BYTE* d, DWORD cb)
{
	return gravar_cache(h, 1, uuid, fresh, nome, len_w(nome), d, cb);
}

static LONG icone(SCARDCONTEXT h, int wide, const void* rd, size_t rlen, BYTE* pb, DWORD* pcb)
{
	wbuf b = { 0 };
	uint32_t modo = modo_saida(pb, pcb);
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	w_bytes(&b, rd, rlen);
	w_u32(&b, modo);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_READERICON, &b, &resp, &n, ESPERA_PADRAO);
	if (resp && n)
	{
		rbuf r = { resp, n, 0, 0 };
		st = entregar_saida(&r, st, modo, pb, pcb, 1);
	}
	free(resp);
	return st;
}
API LONG SCardGetReaderIconA(SCARDCONTEXT h, const char* rd, BYTE* pb, DWORD* pcb)
{
	return icone(h, 0, rd, len_a(rd), pb, pcb);
}
API LONG SCardGetReaderIconW(SCARDCONTEXT h, const WCHAR* rd, BYTE* pb, DWORD* pcb)
{
	return icone(h, 1, rd, len_w(rd), pb, pcb);
}

static LONG tipo_disp(SCARDCONTEXT h, int wide, const void* rd, size_t rlen, DWORD* pid)
{
	if (!pid)
		return E_INVALID_PARAMETER;
	wbuf b = { 0 };
	w_u64(&b, h);
	w_u32(&b, (uint32_t)wide);
	w_bytes(&b, rd, rlen);
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_DEVICETYPEID, &b, &resp, &n, ESPERA_PADRAO);
	if (st == S_OK_)
	{
		rbuf r = { resp, n, 0, 0 };
		*pid = r_u32(&r);
		if (r.err)
			st = E_COMM;
	}
	free(resp);
	return st;
}
API LONG SCardGetDeviceTypeIdA(SCARDCONTEXT h, const char* rd, DWORD* p)
{
	return tipo_disp(h, 0, rd, len_a(rd), p);
}
API LONG SCardGetDeviceTypeIdW(SCARDCONTEXT h, const WCHAR* rd, DWORD* p)
{
	return tipo_disp(h, 1, rd, len_w(rd), p);
}

API LONG SCardFreeMemory(SCARDCONTEXT h, const void* pv)
{
	(void)h;
	free((void*)pv);
	return S_OK_;
}

/* O canal só testa se é não nulo e devolve em SCardReleaseStartedEvent. */
static int g_evento_iniciado;
API HANDLE SCardAccessStartedEvent(void)
{
	return &g_evento_iniciado;
}
API void SCardReleaseStartedEvent(void)
{
}

/* Usado pelos testes: mede a ida e volta. */
API LONG PocketDeskScardPing(void)
{
	wbuf b = { 0 };
	uint8_t* resp;
	size_t n;
	LONG st = chamar(OP_PING, &b, &resp, &n, ESPERA_PADRAO);
	free(resp);
	return st;
}

/*
 * Funções que o canal não usa ou que alterariam o banco de leitores do notebook (introduzir,
 * esquecer, agrupar): recusadas. Todas devolvem LONG; os argumentos são ignorados (no ABI do
 * ARM64/x86-64 quem chama limpa a pilha, então ignorar argumentos é seguro).
 */
#define NAO(nome)        \
	API LONG nome(void)  \
	{                    \
		return E_UNSUPPORTED; \
	}
NAO(SCardListCardsA)
NAO(SCardListCardsW)
NAO(SCardListInterfacesA)
NAO(SCardListInterfacesW)
NAO(SCardGetProviderIdA)
NAO(SCardGetProviderIdW)
NAO(SCardGetCardTypeProviderNameA)
NAO(SCardGetCardTypeProviderNameW)
NAO(SCardIntroduceReaderGroupA)
NAO(SCardIntroduceReaderGroupW)
NAO(SCardForgetReaderGroupA)
NAO(SCardForgetReaderGroupW)
NAO(SCardIntroduceReaderA)
NAO(SCardIntroduceReaderW)
NAO(SCardForgetReaderA)
NAO(SCardForgetReaderW)
NAO(SCardAddReaderToGroupA)
NAO(SCardAddReaderToGroupW)
NAO(SCardRemoveReaderFromGroupA)
NAO(SCardRemoveReaderFromGroupW)
NAO(SCardIntroduceCardTypeA)
NAO(SCardIntroduceCardTypeW)
NAO(SCardSetCardTypeProviderNameA)
NAO(SCardSetCardTypeProviderNameW)
NAO(SCardForgetCardTypeA)
NAO(SCardForgetCardTypeW)
NAO(SCardLocateCardsByATRA)
NAO(SCardLocateCardsByATRW)
NAO(SCardUIDlgSelectCardA)
NAO(SCardUIDlgSelectCardW)
NAO(GetOpenCardNameA)
NAO(GetOpenCardNameW)
NAO(SCardDlgExtendedError)
NAO(SCardGetReaderDeviceInstanceIdA)
NAO(SCardGetReaderDeviceInstanceIdW)
NAO(SCardListReadersWithDeviceInstanceIdA)
NAO(SCardListReadersWithDeviceInstanceIdW)
NAO(SCardAudit)
