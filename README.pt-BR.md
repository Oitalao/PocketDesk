[English](README.md) | **Português (Brasil)**

# PocketDesk

Use os programas do seu computador Windows no celular Android, numa tela feita para o celular.

O PocketDesk não é um espelho da tela do computador. O Windows desenha os programas no tamanho do celular, com letras legíveis, e o dedo funciona como mouse: tocar clica, segurar abre o botão direito, arrastar move as coisas. Ele usa a Área de Trabalho Remota, que já vem no Windows; por isso os programas continuam rodando no computador com tudo o que têm lá: sites com login, certificados, arquivos e impressoras.

O app é em português.

É um projeto pessoal, feito para meu uso e testado só no meu equipamento (um notebook com Windows 11 Pro e um celular Motorola). Lá funciona bem, mas não há suporte. Leia os requisitos antes de instalar.

## Baixar

- **Celular:** [PocketDesk.apk](https://github.com/Oitalao/PocketDesk/releases/latest/download/PocketDesk.apk)
- **Computador:** [PocketDesk-setup.exe](https://github.com/Oitalao/PocketDesk/releases/latest/download/PocketDesk-setup.exe)

Todos os arquivos e as somas de conferência (`SHA256SUMS.txt`) estão na [página de downloads](https://github.com/Oitalao/PocketDesk/releases/latest).

## O que precisa

- **Windows 10 ou 11 Pro, Enterprise ou Education.** O Windows **Home não serve**: ele não aceita conexões de Área de Trabalho Remota. (Para ver o seu: Configurações > Sistema > Sobre > Edição.)
- Uma conta do Windows **com senha**. O PIN e a digital do Windows Hello não valem para conexão remota. Com conta Microsoft, o usuário é o seu e-mail e a senha é a da conta Microsoft.
- Um celular com **Android 11 ou mais novo** e processador de 64 bits (quase todo celular de 2019 para cá). O app ocupa uns 90 MB.
- **[Tailscale](https://tailscale.com)** (grátis para uso pessoal) no computador e no celular, entrando com a mesma conta. Ele liga o celular ao computador de qualquer lugar, com segurança, sem mexer no roteador. O instalador só aceita conexões que chegam pelo Tailscale, a não ser que você libere também a rede local.
- O computador precisa estar ligado e com internet. Não precisa de ninguém na frente dele: pode ficar na tela de bloqueio.

## Primeira vez, passo a passo

1. **No computador**, instale o Tailscale e entre na sua conta. Depois abra o `PocketDesk-setup.exe` (ele pede permissão de administrador, porque liga a Área de Trabalho Remota). Se for usar só em casa, no mesmo Wi-Fi, pode marcar "Aceitar também conexões da rede local".
2. **No celular**, instale o Tailscale e entre com a mesma conta. No app do Tailscale, ache o computador e anote o endereço dele (começa com `100.`).
3. **No celular**, baixe e abra o `PocketDesk.apk` (permita "instalar apps desconhecidos" quando o Android perguntar).
4. Abra o PocketDesk, toque em **Adicionar computador** e preencha:
   - **Nome:** o que quiser, por exemplo "Notebook";
   - **Endereço no Tailscale:** o endereço do passo 2;
   - **Usuário:** o seu usuário do Windows (com conta Microsoft, o e-mail);
   - **Senha do computador:** a sua senha do Windows.
5. Toque no computador para conectar. Antes, o celular pede a sua digital ou o PIN da tela de bloqueio. O app guarda a identidade do computador (o certificado) na primeira conexão; se um dia ela mudar, ele avisa antes de seguir.

## Como usar

- **Tocar** = clique. **Tocar duas vezes** = clique duplo.
- **Segurar e soltar** = botão direito. **Tocar com dois dedos** = botão direito também.
- **Segurar e arrastar** = arrastar com o botão apertado (mover janelas, selecionar texto, levar arquivos de uma pasta a outra).
- **Arrastar sem segurar** = rolar. **Abrir e fechar dois dedos** = ampliar a imagem no celular.
- O **teclado abre sozinho** quando você toca num campo de texto do computador, e a imagem desliza para o campo ficar à vista. Funciona com teclado ABNT2 e americano, inclusive em terminais (Prompt de Comando, PowerShell, Windows Terminal).
- O **botão laranja** (ou o voltar do celular) abre o menu: teclado, segurar o Ctrl (escolher vários arquivos um a um) ou o Shift, selecionar tudo, Iniciar, copiar, colar, Enter e setas, os seus programas, como usar o toque, tamanho das letras e desconectar.
- Copiar e colar funcionam nos dois sentidos, e o som do computador sai no celular.
- Ao escolher **Desconectar** no menu, o computador é bloqueado (como no Win+L). Se a conexão só cair, a sessão espera você e o app reconecta.
- Cada computador pode ter uma lista de programas (toque longo nele) para abrir o app já dentro de um deles.

Bom saber:

- O Windows permite uma sessão por usuário. Enquanto você usa o computador pelo celular, a tela dele fica bloqueada; se alguém entrar no computador com a mesma conta, o celular é desconectado (e vice-versa). O que estava aberto continua aberto.
- O ajudante do computador (instalado pelo instalador) é quem abre o teclado no celular e mantém as janelas dentro da tela do celular. Sem ele, a sessão funciona, mas o teclado é aberto à mão.

## Token ou cartão inteligente (avançado, opcional)

Numa sessão de Área de Trabalho Remota, o Windows procura cartões inteligentes no celular, e o Android não tem nenhum. O PocketDesk consegue levar para a sessão do celular o token ou cartão plugado no próprio computador (útil, por exemplo, para assinar documentos com certificado digital):

1. Rode o instalador de novo e marque **Ponte do token**. No fim, ele mostra uma chave de 64 letras e números. Copie e mande para o seu celular de forma privada.
2. No app, toque longo no computador > **Editar** > cole a chave em **Chave do token** e salve.

A ponte só funciona pelo Tailscale e só para quem tem a chave. Para parar de usar, rode o instalador de novo sem essa opção. O PIN do token é digitado na janela do Windows, como sempre.

## Atualizações

O app e o ajudante do computador procuram versão nova no GitHub no máximo uma vez a cada 12 horas. Só pedem o número da versão; nada sobre você ou seus aparelhos é enviado. Havendo versão nova, o app mostra um aviso com o botão **Atualizar**, que baixa o APK novo; no computador, uma mensagem pergunta se quer baixar e instalar (o instalador é conferido com o `SHA256SUMS.txt`).

## Desinstalar

- Computador: Configurações > Aplicativos > PocketDesk > Desinstalar. Sai o ajudante, a ponte do token e as regras de firewall, e a Área de Trabalho Remota volta a ficar como estava antes da instalação.
- Celular: desinstale o app normalmente. As senhas ficam só no celular, cifradas com uma chave que nunca sai dele.

## Privacidade e segurança

- A conexão é Área de Trabalho Remota com Autenticação no Nível da Rede, dentro da rede cifrada do Tailscale.
- A senha do Windows fica no celular cifrada pelo Android Keystore, e o app pede a digital ou o PIN antes de cada conexão.
- Sem conta, sem servidor meu, sem estatística de uso. A única consulta que o app e o ajudante fazem sozinhos é a de versão nova.

## Compilar

Este repositório é um fork do [FreeRDP](https://github.com/FreeRDP/FreeRDP) 3.32.2. As partes do PocketDesk são:

- `client/Android/Studio/pocketdesk/`: o app Android (Kotlin, sobre o núcleo Android do FreeRDP);
- algumas mudanças no núcleo Android do FreeRDP (`client/Android/Studio/freeRDPCore/`), listadas no [NOTICE](NOTICE);
- `windows/helper/`: o ajudante (C#);
- `windows/token/`: a ponte do token (serviço do Windows em C# e biblioteca Android em C);
- `windows/installer/`: o instalador (Inno Setup 6) e o script que prepara o Windows.

**Android** (Linux ou WSL; JDK 21, Android SDK com NDK 29.0.14206865 e CMake 4.1.2):

```
cd client/Android/Studio
echo "sdk.dir=$HOME/android-sdk" > local.properties
./gradlew :pocketdesk:assembleRelease
```

O primeiro build também baixa e compila as dependências do FreeRDP (OpenSSL, FFmpeg e outras) e demora. Para assinar o APK, ponha `assinatura.properties` (`arquivo=`, `senha=`, `apelido=`) e o keystore numa pasta `chave` ao lado da pasta do repositório, ou passe `-PpastaChave=/caminho`.

**Windows** (Windows 10 ou 11 e [Inno Setup 6](https://jrsoftware.org/isinfo.php); o compilador C# já vem no Windows):

```
powershell -ExecutionPolicy Bypass -File windows\build-windows.ps1
```

O instalador sai em `dist\`.

## Licença e créditos

O PocketDesk é baseado no [FreeRDP](https://www.freerdp.com/), licenciado pela Apache License 2.0. O código próprio do PocketDesk também está na [Apache License 2.0](LICENSE). O [NOTICE](NOTICE) lista as mudanças feitas no FreeRDP e as bibliotecas que vão no app. O README original do FreeRDP está em [README-FreeRDP.md](README-FreeRDP.md).

"Windows" e "Área de Trabalho Remota" são marcas da Microsoft; "Android" é marca do Google; "Tailscale" é marca da Tailscale Inc. Este projeto não tem ligação com nenhuma delas.
