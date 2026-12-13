// PocketDeskToken.exe (serviço "PocketDeskToken") — serviço do Windows (sessão 0, LocalSystem) que
// executa no winscard.dll local as chamadas de cartão inteligente que o app PocketDesk recebe da sessão RDP (canal SCARD) e repassa
// por TCP (libpocketdeskscard.so). Assim o token plugado no notebook aparece dentro da sessão do
// celular. Protocolo descrito em pocketdeskscard.c.
//
// Segurança: escuta só no IP do Tailscale (100.64.0.0/10), aceita só os IPs de "permitir" do
// .ini ("permitir=tailscale" aceita qualquer aparelho da mesma rede Tailscale) e exige HMAC-SHA256 com o segredo de PocketDeskToken.segredo (ACL: SYSTEM e Administradores).
// O tráfego em si vai dentro do túnel WireGuard do Tailscale. O log não registra APDU nem PIN.
//
// Compilar: build.cmd (csc do .NET Framework 4, x64). Rodar no console para teste:
//   PocketDeskToken.exe console
using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.ServiceProcess;
using System.Text;
using System.Threading;

[assembly: System.Reflection.AssemblyTitle("PocketDesk Token")]
[assembly: System.Reflection.AssemblyDescription("PocketDesk Token")]
[assembly: System.Reflection.AssemblyProduct("PocketDesk")]
[assembly: System.Reflection.AssemblyVersion("1.5.1.0")]
[assembly: System.Reflection.AssemblyFileVersion("1.5.1.0")]

static class W
{
	[DllImport("winscard.dll")] public static extern int SCardEstablishContext(uint scope, IntPtr r1, IntPtr r2, out IntPtr ctx);
	[DllImport("winscard.dll")] public static extern int SCardReleaseContext(IntPtr ctx);
	[DllImport("winscard.dll")] public static extern int SCardIsValidContext(IntPtr ctx);
	[DllImport("winscard.dll")] public static extern int SCardCancel(IntPtr ctx);
	[DllImport("winscard.dll")] public static extern int SCardListReadersA(IntPtr ctx, IntPtr groups, IntPtr msz, ref uint pcch);
	[DllImport("winscard.dll")] public static extern int SCardListReadersW(IntPtr ctx, IntPtr groups, IntPtr msz, ref uint pcch);
	[DllImport("winscard.dll")] public static extern int SCardListReaderGroupsA(IntPtr ctx, IntPtr msz, ref uint pcch);
	[DllImport("winscard.dll")] public static extern int SCardListReaderGroupsW(IntPtr ctx, IntPtr msz, ref uint pcch);
	[DllImport("winscard.dll")] public static extern int SCardGetStatusChangeA(IntPtr ctx, uint timeout, IntPtr states, uint n);
	[DllImport("winscard.dll")] public static extern int SCardGetStatusChangeW(IntPtr ctx, uint timeout, IntPtr states, uint n);
	[DllImport("winscard.dll")] public static extern int SCardLocateCardsA(IntPtr ctx, IntPtr cards, IntPtr states, uint n);
	[DllImport("winscard.dll")] public static extern int SCardLocateCardsW(IntPtr ctx, IntPtr cards, IntPtr states, uint n);
	[DllImport("winscard.dll")] public static extern int SCardConnectA(IntPtr ctx, IntPtr reader, uint share, uint pref, out IntPtr card, out uint proto);
	[DllImport("winscard.dll")] public static extern int SCardConnectW(IntPtr ctx, IntPtr reader, uint share, uint pref, out IntPtr card, out uint proto);
	[DllImport("winscard.dll")] public static extern int SCardReconnect(IntPtr card, uint share, uint pref, uint init, out uint proto);
	[DllImport("winscard.dll")] public static extern int SCardDisconnect(IntPtr card, uint disp);
	[DllImport("winscard.dll")] public static extern int SCardBeginTransaction(IntPtr card);
	[DllImport("winscard.dll")] public static extern int SCardEndTransaction(IntPtr card, uint disp);
	[DllImport("winscard.dll")] public static extern int SCardStatusA(IntPtr card, IntPtr names, ref uint pcch, out uint state, out uint proto, IntPtr atr, ref uint pcbatr);
	[DllImport("winscard.dll")] public static extern int SCardStatusW(IntPtr card, IntPtr names, ref uint pcch, out uint state, out uint proto, IntPtr atr, ref uint pcbatr);
	[DllImport("winscard.dll")] public static extern int SCardTransmit(IntPtr card, IntPtr sendPci, IntPtr sbuf, uint slen, IntPtr recvPci, IntPtr rbuf, ref uint pcbrecv);
	[DllImport("winscard.dll")] public static extern int SCardGetTransmitCount(IntPtr card, out uint count);
	[DllImport("winscard.dll")] public static extern int SCardControl(IntPtr card, uint code, IntPtr inb, uint cbin, IntPtr outb, uint cbout, out uint ret);
	[DllImport("winscard.dll")] public static extern int SCardGetAttrib(IntPtr card, uint attr, IntPtr pb, ref uint pcb);
	[DllImport("winscard.dll")] public static extern int SCardSetAttrib(IntPtr card, uint attr, IntPtr pb, uint cb);
	[DllImport("winscard.dll")] public static extern int SCardReadCacheA(IntPtr ctx, IntPtr uuid, uint fresh, IntPtr name, IntPtr data, ref uint pcb);
	[DllImport("winscard.dll")] public static extern int SCardReadCacheW(IntPtr ctx, IntPtr uuid, uint fresh, IntPtr name, IntPtr data, ref uint pcb);
	[DllImport("winscard.dll")] public static extern int SCardWriteCacheA(IntPtr ctx, IntPtr uuid, uint fresh, IntPtr name, IntPtr data, uint cb);
	[DllImport("winscard.dll")] public static extern int SCardWriteCacheW(IntPtr ctx, IntPtr uuid, uint fresh, IntPtr name, IntPtr data, uint cb);
	[DllImport("winscard.dll")] public static extern int SCardGetReaderIconA(IntPtr ctx, IntPtr reader, IntPtr pb, ref uint pcb);
	[DllImport("winscard.dll")] public static extern int SCardGetReaderIconW(IntPtr ctx, IntPtr reader, IntPtr pb, ref uint pcb);
	[DllImport("winscard.dll")] public static extern int SCardGetDeviceTypeIdA(IntPtr ctx, IntPtr reader, out uint id);
	[DllImport("winscard.dll")] public static extern int SCardGetDeviceTypeIdW(IntPtr ctx, IntPtr reader, out uint id);
}

// ------------------------------------------------------------------ leitura/escrita do protocolo

sealed class Rd
{
	readonly byte[] p; int off;
	public Rd(byte[] p) { this.p = p; }
	public uint U32() { if (off + 4 > p.Length) throw new InvalidDataException(); uint v = BitConverter.ToUInt32(p, off); off += 4; return v; }
	public ulong U64() { if (off + 8 > p.Length) throw new InvalidDataException(); ulong v = BitConverter.ToUInt64(p, off); off += 8; return v; }
	public byte[] Raw(int n) { if (n < 0 || off + n > p.Length) throw new InvalidDataException(); byte[] b = new byte[n]; Buffer.BlockCopy(p, off, b, 0, n); off += n; return b; }
	public byte[] Bytes() { uint n = U32(); if (n == 0xFFFFFFFF) return null; return Raw((int)n); }
}

sealed class Wr
{
	readonly MemoryStream m = new MemoryStream();
	public void U32(uint v) { m.Write(BitConverter.GetBytes(v), 0, 4); }
	public void U64(ulong v) { m.Write(BitConverter.GetBytes(v), 0, 8); }
	public void Raw(byte[] b) { m.Write(b, 0, b.Length); }
	public void Bytes(byte[] b) { if (b == null) { U32(0xFFFFFFFF); return; } U32((uint)b.Length); Raw(b); }
	public byte[] Array() { return m.ToArray(); }
}

// Memória nativa liberada no fim de cada chamada.
sealed class Mem : IDisposable
{
	readonly List<IntPtr> lista = new List<IntPtr>();
	public IntPtr Aloc(int n) { IntPtr p = Marshal.AllocHGlobal(Math.Max(n, 1)); lista.Add(p); for (int i = 0; i < Math.Max(n, 1); i++) Marshal.WriteByte(p, i, 0); return p; }
	public IntPtr De(byte[] b) { if (b == null) return IntPtr.Zero; IntPtr p = Aloc(b.Length); Marshal.Copy(b, 0, p, b.Length); return p; }
	public void Dispose() { foreach (IntPtr p in lista) Marshal.FreeHGlobal(p); lista.Clear(); }
}

// Buffer de saída conforme o modo pedido pelo cliente (AUTOALLOCATE vira buffer grande aqui).
sealed class Saida
{
	public const uint AUTO = 0xFFFFFFFF, NULO = 0xFFFFFFFE;
	const int MAX = 256 * 1024;
	public IntPtr Ptr; public uint Cb; readonly int unidade; readonly uint cap;
	public Saida(Mem m, uint modo, int unidade)
	{
		this.unidade = unidade;
		if (modo == NULO) { Ptr = IntPtr.Zero; Cb = 0; cap = 0; return; }
		cap = modo == AUTO ? (uint)(MAX / unidade) : Math.Min(modo, (uint)(MAX / unidade));
		Ptr = m.Aloc((int)cap * unidade);
		Cb = cap;
	}
	public void Escrever(Wr w, int st)
	{
		w.U32(Cb);
		if (st != 0 || Ptr == IntPtr.Zero) { w.Bytes(null); return; }
		int n = (int)Math.Min(Cb, cap) * unidade;
		byte[] b = new byte[n];
		Marshal.Copy(Ptr, b, 0, n);
		w.Bytes(b);
	}
}

// ------------------------------------------------------------------ uma conexão do app

sealed class Conexao
{
	const int E_INVALID_HANDLE = unchecked((int)0x80100003);
	const int E_INVALID_PARAMETER = unchecked((int)0x80100004);
	const int E_UNSUPPORTED = unchecked((int)0x80100022);
	const int E_INTERNAL = unchecked((int)0x80100001);
	const uint SCARD_RESET_CARD = 1;
	static long proximoId = DateTime.UtcNow.Ticks & 0xFFFFFFFFFFFL;

	readonly Socket sock;
	readonly NetworkStream ns;
	readonly object escrita = new object();
	readonly object mapa = new object();
	readonly Dictionary<ulong, IntPtr> contextos = new Dictionary<ulong, IntPtr>();
	readonly Dictionary<ulong, KeyValuePair<IntPtr, ulong>> cartoes = new Dictionary<ulong, KeyValuePair<IntPtr, ulong>>();
	readonly string quem;
	int pedidos, transmits;
	volatile bool fechada;

	public Conexao(Socket s, string quem) { sock = s; ns = new NetworkStream(s, false); this.quem = quem; }

	static ulong NovoId() { return (ulong)Interlocked.Increment(ref proximoId); }

	public void Rodar(byte[] segredo)
	{
		try
		{
			sock.NoDelay = true;
			byte[] ka = new byte[12];
			BitConverter.GetBytes(1u).CopyTo(ka, 0);
			BitConverter.GetBytes(15000u).CopyTo(ka, 4);
			BitConverter.GetBytes(5000u).CopyTo(ka, 8);
			sock.IOControl(IOControlCode.KeepAliveValues, ka, null);
			sock.ReceiveTimeout = 10000;

			byte[] nonce = new byte[32];
			using (var rng = new RNGCryptoServiceProvider()) rng.GetBytes(nonce);
			byte[] ola = new byte[40];
			Encoding.ASCII.GetBytes("ITXS").CopyTo(ola, 0);
			BitConverter.GetBytes(1u).CopyTo(ola, 4);
			nonce.CopyTo(ola, 8);
			ns.Write(ola, 0, ola.Length);
			// v1 (app 1.2): HMAC("ITXS1"||nonce) -> u32 0. v2 (app 1.3, mútua): HMAC("ITXS2"||nonce)
			// + desafio[32] -> u32 0 + HMAC("ITXS2S"||nonce||desafio). O "olá" é o mesmo nos dois.
			byte[] mac = LerTudo(32);
			bool v1, v2;
			using (var h = new HMACSHA256(segredo))
			{
				v1 = Igual(mac, h.ComputeHash(Juntar("ITXS1", nonce, null)));
				v2 = Igual(mac, h.ComputeHash(Juntar("ITXS2", nonce, null)));
			}
			if (!v1 && !v2) { Servico.Log("recusado " + quem + ": segredo errado"); return; }
			if (v2)
			{
				byte[] desafio = LerTudo(32);
				byte[] resp = new byte[36];
				using (var h = new HMACSHA256(segredo)) h.ComputeHash(Juntar("ITXS2S", nonce, desafio)).CopyTo(resp, 4);
				ns.Write(resp, 0, resp.Length);
			}
			else ns.Write(new byte[4], 0, 4);
			sock.ReceiveTimeout = 0;
			Servico.Log("conectado " + quem + (v2 ? " (v2, mutua)" : " (v1)"));

			for (;;)
			{
				byte[] cab = LerTudo(4);
				uint len = BitConverter.ToUInt32(cab, 0);
				if (len < 8 || len > (1u << 20)) throw new InvalidDataException("quadro invalido");
				byte[] corpo = LerTudo((int)len);
				uint id = BitConverter.ToUInt32(corpo, 0);
				uint op = BitConverter.ToUInt32(corpo, 4);
				byte[] dados = new byte[len - 8];
				Buffer.BlockCopy(corpo, 8, dados, 0, dados.Length);
				Interlocked.Increment(ref pedidos);
				// Cada pedido em thread própria: GetStatusChange/BeginTransaction podem bloquear,
				// e o Cancel tem de chegar enquanto isso.
				var t = new Thread(() => Atender(id, op, dados));
				t.IsBackground = true;
				t.Start();
			}
		}
		catch (Exception e)
		{
			if (!(e is EndOfStreamException) && !(e is IOException) && !(e is SocketException) && !(e is ObjectDisposedException))
				Servico.Log("erro " + quem + ": " + e.GetType().Name + " " + e.Message);
		}
		finally
		{
			Fechar();
		}
	}

	static byte[] Juntar(string rotulo, byte[] a, byte[] b)
	{
		byte[] r = Encoding.ASCII.GetBytes(rotulo);
		byte[] m = new byte[r.Length + a.Length + (b == null ? 0 : b.Length)];
		r.CopyTo(m, 0);
		a.CopyTo(m, r.Length);
		if (b != null) b.CopyTo(m, r.Length + a.Length);
		return m;
	}

	static bool Igual(byte[] x, byte[] y)
	{
		int dif = x.Length ^ y.Length;
		for (int i = 0; i < Math.Min(x.Length, y.Length); i++) dif |= x[i] ^ y[i];
		return dif == 0;
	}

	byte[] LerTudo(int n)
	{
		byte[] b = new byte[n];
		int o = 0;
		while (o < n)
		{
			int r = ns.Read(b, o, n - o);
			if (r <= 0) throw new EndOfStreamException();
			o += r;
		}
		return b;
	}

	// Conexão caiu ou foi encerrada: devolve tudo ao Windows para o token nunca ficar preso.
	void Fechar()
	{
		fechada = true;
		List<IntPtr> cs, xs;
		lock (mapa)
		{
			cs = new List<IntPtr>();
			foreach (var kv in cartoes) cs.Add(kv.Value.Key);
			xs = new List<IntPtr>(contextos.Values);
			cartoes.Clear();
			contextos.Clear();
		}
		// Reset: se a sessão tinha feito login no cartão (PIN), o estado autenticado não sobra.
		foreach (IntPtr c in cs) W.SCardDisconnect(c, SCARD_RESET_CARD);
		foreach (IntPtr x in xs) { W.SCardCancel(x); W.SCardReleaseContext(x); }
		try { sock.Close(); } catch { }
		Servico.Log("encerrado " + quem + " (pedidos " + pedidos + ", transmit " + transmits + ", liberados " + cs.Count + " cartao(oes) e " + xs.Count + " contexto(s))");
		Servico.ConexaoFechou(this);
	}

	public void Derrubar() { try { sock.Close(); } catch { } }

	IntPtr Ctx(ulong id) { lock (mapa) { IntPtr p; return contextos.TryGetValue(id, out p) ? p : IntPtr.Zero; } }
	IntPtr Card(ulong id) { lock (mapa) { KeyValuePair<IntPtr, ulong> p; return cartoes.TryGetValue(id, out p) ? p.Key : IntPtr.Zero; } }

	void Responder(uint id, int st, byte[] dados)
	{
		if (fechada) return;
		byte[] q = new byte[12 + dados.Length];
		BitConverter.GetBytes((uint)(8 + dados.Length)).CopyTo(q, 0);
		BitConverter.GetBytes(id).CopyTo(q, 4);
		BitConverter.GetBytes(st).CopyTo(q, 8);
		Buffer.BlockCopy(dados, 0, q, 12, dados.Length);
		try { lock (escrita) ns.Write(q, 0, q.Length); }
		catch { Derrubar(); }
	}

	void Atender(uint id, uint op, byte[] dados)
	{
		int st;
		var w = new Wr();
		DateTime inicio = DateTime.UtcNow;
		try
		{
			using (var m = new Mem()) st = Executar(op, new Rd(dados), w, m);
		}
		catch (InvalidDataException) { st = E_INVALID_PARAMETER; w = new Wr(); }
		catch (Exception e) { Servico.Log("falha op " + op + ": " + e.GetType().Name); st = E_INTERNAL; w = new Wr(); }
		// Log por chamada (só op, código e duração; nunca dados) quando o .ini tem detalhe=1.
		if (Servico.Detalhe)
			Servico.Log("op " + op + " -> 0x" + st.ToString("X8") + " (" + (int)(DateTime.UtcNow - inicio).TotalMilliseconds + " ms, " + dados.Length + " bytes)");
		Responder(id, st, w.Array());
	}

	// Estados de leitor (SCARD_READERSTATE, 64 bytes no x64): ponteiro, ponteiro, 3 DWORD, ATR[36].
	static IntPtr MontarEstados(Mem m, Rd r, out uint n)
	{
		n = r.U32();
		if (n > 64) throw new InvalidDataException();
		IntPtr arr = m.Aloc((int)n * 64);
		for (int i = 0; i < n; i++)
		{
			IntPtr e = arr + i * 64;
			Marshal.WriteIntPtr(e, 0, m.De(r.Bytes()));
			Marshal.WriteIntPtr(e, 8, IntPtr.Zero);
			Marshal.WriteInt32(e, 16, (int)r.U32());
			Marshal.WriteInt32(e, 20, (int)r.U32());
			Marshal.WriteInt32(e, 24, (int)r.U32());
			byte[] atr = r.Raw(36);
			Marshal.Copy(atr, 0, e + 28, 36);
		}
		return arr;
	}

	static void DevolverEstados(Wr w, IntPtr arr, uint n)
	{
		w.U32(n);
		for (int i = 0; i < n; i++)
		{
			IntPtr e = arr + i * 64;
			w.U32((uint)Marshal.ReadInt32(e, 20));
			w.U32((uint)Marshal.ReadInt32(e, 24));
			byte[] atr = new byte[36];
			Marshal.Copy(e + 28, atr, 0, 36);
			w.Raw(atr);
		}
	}

	// SCARD_IO_REQUEST: dwProtocol, cbPciLength, extra.
	static IntPtr MontarPci(Mem m, Rd r, out int tamanho)
	{
		tamanho = 0;
		if (r.U32() == 0) return IntPtr.Zero;
		uint proto = r.U32();
		byte[] extra = r.Bytes() ?? new byte[0];
		if (extra.Length > 1024) throw new InvalidDataException();
		tamanho = 8 + extra.Length;
		IntPtr p = m.Aloc(tamanho);
		Marshal.WriteInt32(p, 0, (int)proto);
		Marshal.WriteInt32(p, 4, tamanho);
		Marshal.Copy(extra, 0, p + 8, extra.Length);
		return p;
	}

	int Executar(uint op, Rd r, Wr w, Mem m)
	{
		int st;
		switch (op)
		{
			case 24: // PING
				return 0;
			case 1: // ESTABLISH
			{
				uint scope = r.U32();
				IntPtr ctx;
				st = W.SCardEstablishContext(scope, IntPtr.Zero, IntPtr.Zero, out ctx);
				if (st == 0)
				{
					ulong id = NovoId();
					lock (mapa)
					{
						if (fechada) { W.SCardReleaseContext(ctx); return E_INVALID_HANDLE; }
						contextos[id] = ctx;
					}
					w.U64(id);
				}
				return st;
			}
			case 2: // RELEASE
			{
				ulong id = r.U64();
				IntPtr ctx;
				lock (mapa)
				{
					if (!contextos.TryGetValue(id, out ctx)) return E_INVALID_HANDLE;
					contextos.Remove(id);
					// o Windows libera os cartões do contexto junto
					var tirar = new List<ulong>();
					foreach (var kv in cartoes) if (kv.Value.Value == id) tirar.Add(kv.Key);
					foreach (ulong k in tirar) cartoes.Remove(k);
				}
				return W.SCardReleaseContext(ctx);
			}
			case 3: { IntPtr c = Ctx(r.U64()); return c == IntPtr.Zero ? E_INVALID_HANDLE : W.SCardIsValidContext(c); }
			case 7: { IntPtr c = Ctx(r.U64()); return c == IntPtr.Zero ? E_INVALID_HANDLE : W.SCardCancel(c); }
			case 4: // LISTREADERS
			{
				IntPtr c = Ctx(r.U64()); bool wide = r.U32() != 0; byte[] grupos = r.Bytes(); uint modo = r.U32();
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				var s = new Saida(m, modo, wide ? 2 : 1);
				st = wide ? W.SCardListReadersW(c, m.De(grupos), s.Ptr, ref s.Cb) : W.SCardListReadersA(c, m.De(grupos), s.Ptr, ref s.Cb);
				s.Escrever(w, st);
				return st;
			}
			case 5: // LISTGROUPS
			{
				IntPtr c = Ctx(r.U64()); bool wide = r.U32() != 0; uint modo = r.U32();
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				var s = new Saida(m, modo, wide ? 2 : 1);
				st = wide ? W.SCardListReaderGroupsW(c, s.Ptr, ref s.Cb) : W.SCardListReaderGroupsA(c, s.Ptr, ref s.Cb);
				s.Escrever(w, st);
				return st;
			}
			case 6: // GETSTATUSCHANGE
			{
				IntPtr c = Ctx(r.U64()); bool wide = r.U32() != 0; uint timeout = r.U32();
				uint n; IntPtr arr = MontarEstados(m, r, out n);
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				st = wide ? W.SCardGetStatusChangeW(c, timeout, arr, n) : W.SCardGetStatusChangeA(c, timeout, arr, n);
				DevolverEstados(w, arr, n);
				return st;
			}
			case 23: // LOCATECARDS
			{
				IntPtr c = Ctx(r.U64()); bool wide = r.U32() != 0; byte[] cards = r.Bytes();
				uint n; IntPtr arr = MontarEstados(m, r, out n);
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				st = wide ? W.SCardLocateCardsW(c, m.De(cards), arr, n) : W.SCardLocateCardsA(c, m.De(cards), arr, n);
				DevolverEstados(w, arr, n);
				return st;
			}
			case 8: // CONNECT
			{
				ulong cid = r.U64(); bool wide = r.U32() != 0; byte[] leitor = r.Bytes(); uint share = r.U32(); uint pref = r.U32();
				IntPtr c = Ctx(cid);
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				IntPtr card; uint proto;
				st = wide ? W.SCardConnectW(c, m.De(leitor), share, pref, out card, out proto) : W.SCardConnectA(c, m.De(leitor), share, pref, out card, out proto);
				if (st == 0)
				{
					ulong id = NovoId();
					lock (mapa)
					{
						if (fechada || !contextos.ContainsKey(cid)) { W.SCardDisconnect(card, SCARD_RESET_CARD); return E_INVALID_HANDLE; }
						cartoes[id] = new KeyValuePair<IntPtr, ulong>(card, cid);
					}
					w.U64(id); w.U32(proto);
				}
				return st;
			}
			case 9: // RECONNECT
			{
				IntPtr h = Card(r.U64()); uint share = r.U32(), pref = r.U32(), init = r.U32();
				if (h == IntPtr.Zero) return E_INVALID_HANDLE;
				uint proto; st = W.SCardReconnect(h, share, pref, init, out proto);
				w.U32(proto);
				return st;
			}
			case 10: // DISCONNECT
			{
				ulong id = r.U64(); uint disp = r.U32();
				IntPtr h;
				lock (mapa)
				{
					KeyValuePair<IntPtr, ulong> kv;
					if (!cartoes.TryGetValue(id, out kv)) return E_INVALID_HANDLE;
					cartoes.Remove(id);
					h = kv.Key;
				}
				return W.SCardDisconnect(h, disp);
			}
			case 11: { IntPtr h = Card(r.U64()); return h == IntPtr.Zero ? E_INVALID_HANDLE : W.SCardBeginTransaction(h); }
			case 12: { IntPtr h = Card(r.U64()); uint d = r.U32(); return h == IntPtr.Zero ? E_INVALID_HANDLE : W.SCardEndTransaction(h, d); }
			case 13: // STATUS
			{
				IntPtr h = Card(r.U64()); bool wide = r.U32() != 0; uint mn = r.U32(), ma = r.U32();
				if (h == IntPtr.Zero) return E_INVALID_HANDLE;
				var sn = new Saida(m, mn, wide ? 2 : 1); var sa = new Saida(m, ma, 1);
				uint estado, proto;
				st = wide ? W.SCardStatusW(h, sn.Ptr, ref sn.Cb, out estado, out proto, sa.Ptr, ref sa.Cb)
				          : W.SCardStatusA(h, sn.Ptr, ref sn.Cb, out estado, out proto, sa.Ptr, ref sa.Cb);
				w.U32(estado); w.U32(proto);
				sn.Escrever(w, st); sa.Escrever(w, st);
				return st;
			}
			case 14: // TRANSMIT
			{
				IntPtr h = Card(r.U64());
				int tsend; IntPtr spci = MontarPci(m, r, out tsend);
				byte[] envio = r.Bytes();
				int trecv; IntPtr rpci = MontarPci(m, r, out trecv);
				uint modo = r.U32();
				if (h == IntPtr.Zero) return E_INVALID_HANDLE;
				var s = new Saida(m, modo, 1);
				Interlocked.Increment(ref transmits);
				st = W.SCardTransmit(h, spci, m.De(envio), envio == null ? 0u : (uint)envio.Length, rpci, s.Ptr, ref s.Cb);
				s.Escrever(w, st);
				if (rpci != IntPtr.Zero)
				{
					w.U32((uint)Marshal.ReadInt32(rpci, 0));
					byte[] extra = new byte[trecv - 8];
					Marshal.Copy(rpci + 8, extra, 0, extra.Length);
					w.Bytes(extra);
				}
				return st;
			}
			case 15: // CONTROL
			{
				IntPtr h = Card(r.U64()); uint code = r.U32(); byte[] entrada = r.Bytes(); uint modo = r.U32();
				if (h == IntPtr.Zero) return E_INVALID_HANDLE;
				var s = new Saida(m, modo, 1);
				uint ret;
				st = W.SCardControl(h, code, m.De(entrada), entrada == null ? 0u : (uint)entrada.Length, s.Ptr, s.Cb, out ret);
				s.Cb = ret;
				s.Escrever(w, st);
				return st;
			}
			case 16: // GETATTRIB
			{
				IntPtr h = Card(r.U64()); uint attr = r.U32(); uint modo = r.U32();
				if (h == IntPtr.Zero) return E_INVALID_HANDLE;
				var s = new Saida(m, modo, 1);
				st = W.SCardGetAttrib(h, attr, s.Ptr, ref s.Cb);
				s.Escrever(w, st);
				return st;
			}
			case 17: // SETATTRIB
			{
				IntPtr h = Card(r.U64()); uint attr = r.U32(); byte[] b = r.Bytes();
				if (h == IntPtr.Zero) return E_INVALID_HANDLE;
				return W.SCardSetAttrib(h, attr, m.De(b), b == null ? 0u : (uint)b.Length);
			}
			case 18: // TRANSMITCOUNT
			{
				IntPtr h = Card(r.U64());
				if (h == IntPtr.Zero) return E_INVALID_HANDLE;
				uint n; st = W.SCardGetTransmitCount(h, out n); w.U32(n);
				return st;
			}
			case 19: // READCACHE
			{
				IntPtr c = Ctx(r.U64()); bool wide = r.U32() != 0; byte[] uuid = r.Raw(16); uint fresh = r.U32(); byte[] nome = r.Bytes(); uint modo = r.U32();
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				var s = new Saida(m, modo, 1);
				st = wide ? W.SCardReadCacheW(c, m.De(uuid), fresh, m.De(nome), s.Ptr, ref s.Cb) : W.SCardReadCacheA(c, m.De(uuid), fresh, m.De(nome), s.Ptr, ref s.Cb);
				s.Escrever(w, st);
				return st;
			}
			case 20: // WRITECACHE
			{
				IntPtr c = Ctx(r.U64()); bool wide = r.U32() != 0; byte[] uuid = r.Raw(16); uint fresh = r.U32(); byte[] nome = r.Bytes(); byte[] dados = r.Bytes();
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				uint cb = dados == null ? 0u : (uint)dados.Length;
				return wide ? W.SCardWriteCacheW(c, m.De(uuid), fresh, m.De(nome), m.De(dados), cb) : W.SCardWriteCacheA(c, m.De(uuid), fresh, m.De(nome), m.De(dados), cb);
			}
			case 21: // READERICON
			{
				IntPtr c = Ctx(r.U64()); bool wide = r.U32() != 0; byte[] leitor = r.Bytes(); uint modo = r.U32();
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				var s = new Saida(m, modo, 1);
				st = wide ? W.SCardGetReaderIconW(c, m.De(leitor), s.Ptr, ref s.Cb) : W.SCardGetReaderIconA(c, m.De(leitor), s.Ptr, ref s.Cb);
				s.Escrever(w, st);
				return st;
			}
			case 22: // DEVICETYPEID
			{
				IntPtr c = Ctx(r.U64()); bool wide = r.U32() != 0; byte[] leitor = r.Bytes();
				if (c == IntPtr.Zero) return E_INVALID_HANDLE;
				uint t; st = wide ? W.SCardGetDeviceTypeIdW(c, m.De(leitor), out t) : W.SCardGetDeviceTypeIdA(c, m.De(leitor), out t);
				w.U32(t);
				return st;
			}
		}
		return E_UNSUPPORTED;
	}
}

// ------------------------------------------------------------------ serviço

class Servico : ServiceBase
{
	static readonly string pasta = AppDomain.CurrentDomain.BaseDirectory;
	static readonly object logLock = new object();
	static readonly List<Conexao> conexoes = new List<Conexao>();
	static volatile bool parar;
	static TcpListener ouvinte;
	static Thread principal;

	public static volatile bool Detalhe;

	public static void Log(string s)
	{
		try
		{
			lock (logLock)
			{
				string arq = Path.Combine(pasta, "PocketDeskToken.log");
				var fi = new FileInfo(arq);
				if (fi.Exists && fi.Length > 1024 * 1024)
				{
					string velho = arq + ".1";
					if (File.Exists(velho)) File.Delete(velho);
					File.Move(arq, velho);
				}
				File.AppendAllText(arq, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss.fff") + " " + s + Environment.NewLine);
			}
		}
		catch { }
	}

	public static void ConexaoFechou(Conexao c) { lock (conexoes) conexoes.Remove(c); }

	static Dictionary<string, string> LerIni()
	{
		var d = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
		string arq = Path.Combine(pasta, "PocketDeskToken.ini");
		if (File.Exists(arq))
			foreach (string l in File.ReadAllLines(arq))
			{
				string t = l.Trim();
				if (t.Length == 0 || t[0] == '#' || t[0] == ';') continue;
				int i = t.IndexOf('=');
				if (i > 0) d[t.Substring(0, i).Trim()] = t.Substring(i + 1).Trim();
			}
		return d;
	}

	static bool EhTailscale(IPAddress a)
	{
		byte[] b = a.GetAddressBytes();
		return b.Length == 4 && b[0] == 100 && (b[1] & 0xC0) == 64;
	}

	// IP local do Tailscale (100.64.0.0/10), ou null se ainda não existe (boot, Tailscale parado).
	static IPAddress IpTailscale()
	{
		foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
		{
			if (ni.OperationalStatus != OperationalStatus.Up) continue;
			foreach (UnicastIPAddressInformation u in ni.GetIPProperties().UnicastAddresses)
				if (u.Address.AddressFamily == AddressFamily.InterNetwork && EhTailscale(u.Address)) return u.Address;
		}
		return null;
	}

	static bool IpExiste(IPAddress ip)
	{
		foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
			foreach (UnicastIPAddressInformation u in ni.GetIPProperties().UnicastAddresses)
				if (u.Address.Equals(ip)) return true;
		return false;
	}

	static byte[] LerSegredo()
	{
		string t = File.ReadAllText(Path.Combine(pasta, "PocketDeskToken.segredo")).Trim();
		if (t.Length < 32 || t.Length % 2 != 0) throw new InvalidDataException("segredo invalido");
		byte[] b = new byte[t.Length / 2];
		for (int i = 0; i < b.Length; i++) b[i] = Convert.ToByte(t.Substring(2 * i, 2), 16);
		return b;
	}

	static void Laco()
	{
		Log("iniciado (pid " + System.Diagnostics.Process.GetCurrentProcess().Id + ")");
		bool avisouSemIp = false;
		while (!parar)
		{
			try
			{
				var ini = LerIni();
				Detalhe = ini.ContainsKey("detalhe") && ini["detalhe"] == "1";
				int porta = ini.ContainsKey("porta") ? int.Parse(ini["porta"]) : 43893;
				var permitidos = new HashSet<string>();
				if (ini.ContainsKey("permitir"))
					foreach (string p in ini["permitir"].Split(',', ' ', ';'))
						if (p.Trim().Length > 0) permitidos.Add(p.Trim());
				byte[] segredo = LerSegredo();
				IPAddress ip = null;
				string esc = ini.ContainsKey("escutar") ? ini["escutar"] : "auto";
				if (esc == "auto") ip = IpTailscale();
				else if (IpExiste(IPAddress.Parse(esc))) ip = IPAddress.Parse(esc);
				if (ip == null)
				{
					if (!avisouSemIp) Log("sem IP para escutar (" + esc + "); tentando de novo a cada 10 s");
					avisouSemIp = true;
					Dormir(10000);
					continue;
				}
				avisouSemIp = false;
				ouvinte = new TcpListener(ip, porta);
				ouvinte.Server.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ExclusiveAddressUse, true);
				ouvinte.Start(8);
				Log("escutando em " + ip + ":" + porta + ", permitidos: " + string.Join(",", permitidos));
				DateTime iniLido = File.GetLastWriteTimeUtc(Path.Combine(pasta, "PocketDeskToken.ini"));
				IAsyncResult ar = null;
				while (!parar)
				{
					if (ar == null) ar = ouvinte.BeginAcceptSocket(null, null);
					// a cada 15 s confere se o IP ainda existe (Tailscale reiniciou, suspensão)
					if (!ar.AsyncWaitHandle.WaitOne(15000))
					{
						if (!IpExiste(ip)) { Log("IP " + ip + " sumiu; reabrindo"); break; }
						if (File.GetLastWriteTimeUtc(Path.Combine(pasta, "PocketDeskToken.ini")) != iniLido) { Log("ini mudou; reabrindo"); break; }
						continue;
					}
					var feito = ar;
					ar = null;
					Socket s;
					try { s = ouvinte.EndAcceptSocket(feito); } catch (Exception) { break; }
					var ep = (IPEndPoint)s.RemoteEndPoint;
					string quem = ep.Address.ToString();
					bool qualquerTailscale = permitidos.Contains("tailscale") && EhTailscale(ep.Address);
					if (!qualquerTailscale && !permitidos.Contains(quem)) { Log("recusado " + quem + ": IP nao permitido"); s.Close(); continue; }
					Conexao c;
					lock (conexoes)
					{
						if (conexoes.Count >= 8) { Log("recusado " + quem + ": conexoes demais"); s.Close(); continue; }
						c = new Conexao(s, quem + ":" + ep.Port);
						conexoes.Add(c);
					}
					var t = new Thread(() => c.Rodar(segredo));
					t.IsBackground = true;
					t.Start();
				}
			}
			catch (Exception e)
			{
				Log("erro no laco: " + e.GetType().Name + " " + e.Message);
				Dormir(5000);
			}
			finally
			{
				try { if (ouvinte != null) ouvinte.Stop(); } catch { }
				ouvinte = null;
			}
		}
		Log("parado");
	}

	static void Dormir(int ms)
	{
		for (int i = 0; i < ms / 250 && !parar; i++) Thread.Sleep(250);
	}

	public Servico()
	{
		ServiceName = "PocketDeskToken";
		CanStop = true;
		CanShutdown = true;
	}

	protected override void OnStart(string[] args)
	{
		parar = false;
		principal = new Thread(Laco);
		principal.IsBackground = true;
		principal.Start();
	}

	protected override void OnStop()
	{
		parar = true;
		try { if (ouvinte != null) ouvinte.Stop(); } catch { }
		Conexao[] cs;
		lock (conexoes) cs = conexoes.ToArray();
		foreach (var c in cs) c.Derrubar();
		if (principal != null) principal.Join(5000);
		Thread.Sleep(500); // deixa as conexões liberarem cartões e contextos
	}

	protected override void OnShutdown() { OnStop(); }

	static void Main(string[] args)
	{
		if (args.Length > 0 && args[0] == "console")
		{
			Console.WriteLine("PocketDeskToken no console; Ctrl+C para sair. Log em " + pasta);
			Laco();
			return;
		}
		ServiceBase.Run(new Servico());
	}
}
