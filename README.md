**English** | [Português (Brasil)](README.pt-BR.md)

# PocketDesk

Use the programs of your Windows computer on your Android phone, in a screen made for the phone.

PocketDesk is not a mirror of the computer screen. Windows draws the programs at the size of the phone, with letters you can read, and your fingers work like a mouse: tap to click, hold to right-click, drag to move things. It uses Remote Desktop, which is part of Windows, so the programs keep running on the computer with everything they have there: logged-in websites, certificates, files and printers.

The app is in Portuguese (Brazil).

This is a personal project, made for my own use and tested only on my hardware (a Windows 11 Pro notebook and a Motorola phone). It works well there, but there is no support. Read the requirements before installing.

## Download

- **Phone:** [PocketDesk.apk](https://github.com/Oitalao/PocketDesk/releases/latest/download/PocketDesk.apk)
- **Computer:** [PocketDesk-setup.exe](https://github.com/Oitalao/PocketDesk/releases/latest/download/PocketDesk-setup.exe)

All files and their checksums (`SHA256SUMS.txt`) are on the [downloads page](https://github.com/Oitalao/PocketDesk/releases/latest).

## What you need

- **Windows 10 or 11 Pro, Enterprise or Education.** Windows **Home does not work**: it cannot receive Remote Desktop connections. (To see yours: Settings > System > About > Edition.)
- A Windows account **with a password**. The PIN or fingerprint of Windows Hello is not accepted for remote connections. With a Microsoft account, the user name is your e-mail and the password is the Microsoft account password.
- An Android phone with **Android 11 or newer** and a 64-bit processor (almost every phone from 2019 on). The app takes about 90 MB.
- **[Tailscale](https://tailscale.com)** (free for personal use) on the computer and on the phone, signed in with the same account. It connects the phone to the computer from anywhere, safely, without opening anything on your router. The installer only accepts connections that come through Tailscale, unless you also allow the local network.
- The computer must be on and connected to the internet. It does not need anyone in front of it: it can stay on the lock screen.

## First time, step by step

1. **On the computer**, install Tailscale and sign in. Then run `PocketDesk-setup.exe` (it asks for administrator permission, because it turns on Remote Desktop). If you plan to connect only at home, through the same Wi-Fi, you can tick "Also allow connections from the local network".
2. **On the phone**, install Tailscale and sign in with the same account. In the Tailscale app, find your computer and note its address (it starts with `100.`).
3. **On the phone**, download and open `PocketDesk.apk` (allow "install unknown apps" when Android asks).
4. Open PocketDesk, tap **Adicionar computador** (add computer) and fill in:
   - **Nome:** any name, for example "Notebook";
   - **Endereço no Tailscale:** the address from step 2;
   - **Usuário:** your Windows user name (for a Microsoft account, the e-mail);
   - **Senha do computador:** your Windows password.
5. Tap the computer to connect. Each time, the phone first asks for your fingerprint or screen lock PIN. The app remembers the computer's identity (its certificate) from the first connection; if it ever changes, the app warns you before going on.

## How to use

- **Tap** = click. **Double tap** = double-click.
- **Hold and release** = right-click. **Two-finger tap** = right-click too.
- **Hold and then drag** = drag with the mouse button pressed (move windows, select text, drag files).
- **Swipe** = scroll. **Pinch** = zoom in the phone picture.
- The **keyboard opens by itself** when you tap a text field on the computer, and the picture slides so the field stays visible. Brazilian (ABNT2) and US keyboard layouts are supported, including terminals (Command Prompt, PowerShell, Windows Terminal).
- The **orange button** (or the phone Back button) opens the menu: keyboard, hold Ctrl (pick several files one by one) or Shift, select all, Start menu, copy, paste, Enter and arrows, your programs, how to use touch, text size, and disconnect.
- Copy and paste work in both directions, and the computer sound plays on the phone.
- When you choose **Disconnect** in the menu, the computer is locked (as with Win+L). If the connection just drops, the session waits for you and the app reconnects.
- You can keep a list of programs for each computer (long press on it) and open the app directly in one of them.

Things to know:

- Windows allows one session per user. While you use the computer from the phone, its own screen stays locked; if someone signs in on the computer with the same account, the phone is disconnected (and the other way around). Everything you left open stays open.
- The computer's helper (installed by the setup) is what opens the keyboard on the phone and keeps windows inside the phone screen. Without it, the session works, but you open the keyboard by hand.

## Token or smart card (advanced, optional)

Inside a Remote Desktop session, Windows looks for smart cards on the phone, and Android has none. PocketDesk can bring the token or smart card plugged into the computer itself into the phone session (useful, for example, to sign documents with a digital certificate):

1. Run the setup again and tick **Token bridge**. At the end, the setup shows a key of 64 letters and numbers. Copy it and send it to your phone in a private way.
2. In the app, long press the computer > **Editar** > paste the key in **Chave do token** and save.

The bridge works only through Tailscale, and only for devices that know the key. To stop using it, run the setup again without that option. The PIN of the token is typed in the Windows window, as usual.

## Updates

Both the app and the computer helper check GitHub for a new version at most once every 12 hours. Only the version number is requested; nothing about you or your devices is sent. When there is a new version, the app shows a message with an **Atualizar** (update) button, which downloads the new APK; on the computer, a message asks whether to download and install it (the installer is checked against `SHA256SUMS.txt`).

## Uninstall

- Computer: Settings > Apps > PocketDesk > Uninstall. It removes the helper, the token bridge and the firewall rules, and puts Remote Desktop back the way it was before the installation.
- Phone: uninstall the app as usual. Saved passwords are kept only on the phone, encrypted with a key that never leaves it.

## Privacy and security

- The connection is Remote Desktop with Network Level Authentication, inside the Tailscale encrypted network.
- The Windows password is stored on the phone encrypted by the Android Keystore, and the app asks for your fingerprint or PIN before each connection.
- No account, no server of mine, no analytics. The only request the app and the helper make on their own is the update check.

## Building from source

This repository is a fork of [FreeRDP](https://github.com/FreeRDP/FreeRDP) 3.32.2. The PocketDesk parts are:

- `client/Android/Studio/pocketdesk/`: the Android app (Kotlin, on top of FreeRDP's Android core);
- a few changes in FreeRDP's Android core (`client/Android/Studio/freeRDPCore/`), listed in [NOTICE](NOTICE);
- `windows/helper/`: the helper (C#);
- `windows/token/`: the token bridge (Windows service in C#, Android library in C);
- `windows/installer/`: the setup (Inno Setup 6) and the script that prepares Windows.

**Android** (Linux or WSL; JDK 21, Android SDK with NDK 29.0.14206865 and CMake 4.1.2):

```
cd client/Android/Studio
echo "sdk.dir=$HOME/android-sdk" > local.properties
./gradlew :pocketdesk:assembleRelease
```

The first build also downloads and compiles FreeRDP's dependencies (OpenSSL, FFmpeg and others) and takes a while. To sign the APK, put `assinatura.properties` (`arquivo=`, `senha=`, `apelido=`) and the keystore in a folder named `chave` next to the repository folder, or pass `-PpastaChave=/path`.

**Windows** (Windows 10 or 11 and [Inno Setup 6](https://jrsoftware.org/isinfo.php); the C# compiler comes with Windows):

```
powershell -ExecutionPolicy Bypass -File windows\build-windows.ps1
```

The installer goes to `dist\`.

## License and credits

PocketDesk is based on [FreeRDP](https://www.freerdp.com/), licensed under the Apache License 2.0. PocketDesk's own code is also under the [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for the changes made to FreeRDP and for the libraries included in the app. FreeRDP's original README is in [README-FreeRDP.md](README-FreeRDP.md).

"Windows" and "Remote Desktop" are trademarks of Microsoft; "Android" is a trademark of Google; "Tailscale" is a trademark of Tailscale Inc. This project is not affiliated with any of them.
