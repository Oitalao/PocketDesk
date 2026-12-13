// Ajudante do PocketDesk (PocketDeskHelper.exe): roda na sessão do usuário. Quando a sessão é a do celular (RDP) e um
// campo de texto (ou um terminal: console clássico ou Windows Terminal) ganha o foco, avisa o
// app do celular para abrir o teclado e mostrar o campo, informando o layout de teclado ativo.
// Fala só com o próprio aparelho que abriu a sessão (o IP do cliente RDP), pela porta 43890.
// O texto em si NÃO passa por aqui: o app digita teclas de verdade pelo próprio RDP.
using System;
using System.Collections.Generic;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Automation;

[assembly: System.Reflection.AssemblyTitle("PocketDesk Helper")]
[assembly: System.Reflection.AssemblyDescription("PocketDesk Helper")]
[assembly: System.Reflection.AssemblyProduct("PocketDesk")]
[assembly: System.Reflection.AssemblyVersion(Atualizacao.VERSAO + ".0")]
[assembly: System.Reflection.AssemblyFileVersion(Atualizacao.VERSAO + ".0")]

static class Ajudante
{
    const int PORTA = 43890;
    const int SM_REMOTESESSION = 0x1000;
    const int WTSClientAddress = 14;

    [DllImport("user32.dll")] static extern int GetSystemMetrics(int i);
    [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr v);
    [DllImport("user32.dll")] static extern bool SetProcessDPIAware();
    [DllImport("wtsapi32.dll", CharSet = CharSet.Unicode)]
    static extern bool WTSQuerySessionInformationW(IntPtr servidor, int sessao, int classe, out IntPtr buf, out int bytes);
    [DllImport("wtsapi32.dll")] static extern void WTSFreeMemory(IntPtr p);

    [StructLayout(LayoutKind.Sequential)] struct RECT { public int L, T, R, B; }
    [StructLayout(LayoutKind.Sequential)] struct MONITORINFO { public int cbSize; public RECT rcMonitor, rcWork; public int dwFlags; }
    delegate bool EnumProc(IntPtr h, IntPtr p);
    [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc f, IntPtr p);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
    [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr h);
    [DllImport("user32.dll")] static extern IntPtr GetWindow(IntPtr h, int cmd);
    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int i);
    [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out RECT r);
    [DllImport("user32.dll")] static extern IntPtr MonitorFromWindow(IntPtr h, int f);
    [DllImport("user32.dll")] static extern bool GetMonitorInfo(IntPtr m, ref MONITORINFO i);
    [DllImport("user32.dll")] static extern bool ShowWindowAsync(IntPtr h, int cmd);

    // --- Terminal em foco e layout de teclado ativo ---
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetClassName(IntPtr h, StringBuilder s, int max);
    [DllImport("user32.dll")] static extern IntPtr GetAncestor(IntPtr h, int flags);
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [DllImport("user32.dll")] static extern IntPtr GetKeyboardLayout(uint tid);
    [DllImport("user32.dll")] static extern short GetKeyState(int vk);
    [DllImport("user32.dll")] static extern uint SendInput(uint n, INPUT[] i, int tam);

    [StructLayout(LayoutKind.Sequential)]
    struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr extra; }
    [StructLayout(LayoutKind.Explicit)]
    struct INPUT
    {
        [FieldOffset(0)] public uint type;
        [FieldOffset(8)] public KEYBDINPUT ki; // 64 bits: a união começa no byte 8
        [FieldOffset(8)] public long _1; [FieldOffset(16)] public long _2; [FieldOffset(24)] public long _3; [FieldOffset(32)] public long _4; // 40 bytes, como no x64
    }

    /// Modo de teste (--teste): age como se fosse a sessão do celular e avisa 127.0.0.1.
    static bool teste;

    static readonly string arquivoLog = System.IO.Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PocketDesk", "ajudante.log");

    static void Log(string s)
    {
        try
        {
            System.IO.Directory.CreateDirectory(System.IO.Path.GetDirectoryName(arquivoLog));
            var fi = new System.IO.FileInfo(arquivoLog);
            if (fi.Exists && fi.Length > 512 * 1024) fi.Delete();
            System.IO.File.AppendAllText(arquivoLog, DateTime.Now.ToString("dd/MM HH:mm:ss ") + (teste ? "[teste] " : "") + s + Environment.NewLine);
        }
        catch { }
    }

    static bool Remota() { return teste || GetSystemMetrics(SM_REMOTESESSION) != 0; }

    /// No celular, janela redimensionável maior que a tela é maximizada (senão fica cortada); as
    /// outras janelas (diálogos, janelas fixas, popups) que estiverem fora da tela são trazidas
    /// para dentro (TrazerParaDentro).
    static void AjustarJanelas(object _)
    {
        if (!janelasNoTeste && (teste || GetSystemMetrics(SM_REMOTESESSION) == 0))
        {
            // Sessão de volta ao notebook: lá as janelas mudam de tamanho à vontade. Quando o
            // celular entrar de novo, todas são conferidas outra vez.
            lock (vistas) { vistas.Clear(); telaAnterior = ""; }
            return;
        }
        string tela = GetSystemMetrics(0) + "x" + GetSystemMetrics(1);
        lock (vistas)
        {
            // Tela de outro tamanho (outro aparelho, outra escala): todas as janelas são ajustadas de novo.
            if (tela != telaAnterior) { vistas.Clear(); telaAnterior = tela; }
            if (++voltas % 60 == 0)
            {
                var mortas = new List<IntPtr>();
                foreach (var k in vistas.Keys) if (!IsWindow(k)) mortas.Add(k);
                foreach (var k in mortas) vistas.Remove(k);
            }
        }
        EnumWindows((h, p) =>
        {
            try
            {
                if (!IsWindowVisible(h) || IsIconic(h)) return true;
                bool nova = Nova(h);
                if (!Maximizar(h, nova)) TrazerParaDentro(h, nova);
            }
            catch { }
            return true;
        }, IntPtr.Zero);
    }

    /// Cada janela só é ajustada quando aparece (nos primeiros segundos) ou quando a tela muda de
    /// tamanho. Depois disso ela é do usuário: se ele restaurar, encolher ou mover, fica como ele
    /// deixou. Até 07/12/2026 toda janela larga era maximizada de novo a cada segundo, e por isso
    /// não dava para ter janela solta nem movê-la no celular.
    static readonly Dictionary<IntPtr, DateTime> vistas = new Dictionary<IntPtr, DateTime>();
    static string telaAnterior = "";
    static int voltas = 0;
    const double NOVA_SEGUNDOS = 5;

    static bool Nova(IntPtr h)
    {
        lock (vistas)
        {
            DateTime t;
            if (!vistas.TryGetValue(h, out t)) { t = DateTime.Now; vistas[h] = t; }
            return (DateTime.Now - t).TotalSeconds < NOVA_SEGUNDOS;
        }
    }

    const int WS_MAXIMIZEBOX = 0x00010000, WS_THICKFRAME = 0x00040000, WS_CHILD = 0x40000000, WS_CAPTION = 0x00C00000;

    /// Janela principal redimensionável: maximiza quando é nova e não cabe (ou remaximiza a que
    /// ficou maximizada num tamanho antigo). true = cuidada aqui.
    static bool Maximizar(IntPtr h, bool nova)
    {
        bool maximizada = IsZoomed(h);
        if (GetWindow(h, 4) != IntPtr.Zero) return false; // tem dona (caixa de diálogo)
        int st = GetWindowLong(h, -16);
        if ((st & WS_CHILD) != 0 || (st & WS_MAXIMIZEBOX) == 0 || (st & WS_THICKFRAME) == 0) return false;
        RECT r; if (!GetWindowRect(h, out r)) return true;
        var mi = new MONITORINFO(); mi.cbSize = Marshal.SizeOf(typeof(MONITORINFO));
        if (!GetMonitorInfo(MonitorFromWindow(h, 2), ref mi)) return true;
        var w = mi.rcWork; const int folga = 16;
        bool passa = r.R > w.R + folga || r.L < w.L - folga || r.B > w.B + folga;
        bool largo = (r.R - r.L) > (w.R - w.L) * 8 / 10;
        if (maximizada)
        {
            // Maximizada num tamanho antigo (a tela mudou): desmaximiza e maximiza de novo.
            if (passa) { ShowWindowAsync(h, 9); ShowWindowAsync(h, 3); Log("remaximizada janela " + h + " " + r.L + "," + r.T + "," + r.R + "," + r.B + " area " + w.R + "x" + w.B); }
            return true;
        }
        if (nova && (passa || largo)) { ShowWindowAsync(h, 3); Log("maximizada janela " + h); return true; }
        // Janela pequena, ou que o usuário restaurou/moveu: o TrazerParaDentro só a socorre se sumir da tela.
        return false;
    }

    // --- Janela fora da tela (ex.: diálogo do assinador Java que lembra a posição de um monitor
    // maior, x=1911 com tela de 1080): traz para dentro da área de trabalho. ---
    [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr h, int attr, out RECT r, int size);
    [DllImport("dwmapi.dll", EntryPoint = "DwmGetWindowAttribute")] static extern int DwmGetWindowAttributeInt(IntPtr h, int attr, out int v, int size);
    [DllImport("user32.dll", SetLastError = true)] static extern bool SetWindowPos(IntPtr h, IntPtr depois, int x, int y, int cx, int cy, uint flags);
    [DllImport("user32.dll")] static extern bool IsWindow(IntPtr h);
    [StructLayout(LayoutKind.Sequential)]
    struct GUITHREADINFO { public int cbSize, flags; public IntPtr ativa, foco, captura, menu, moveSize, caret; public RECT rcCaret; }
    [DllImport("user32.dll")] static extern bool GetGUIThreadInfo(uint tid, ref GUITHREADINFO g);

    /// Classes do sistema que vivem fora da tela de propósito ou que não são janelas "de usar".
    static readonly HashSet<string> classesIgnoradas = new HashSet<string>(StringComparer.OrdinalIgnoreCase) {
        "Shell_TrayWnd", "Shell_SecondaryTrayWnd", "Progman", "WorkerW", "#32768", "#32769", "#32774",
        "tooltips_class32", "SysShadow", "IPTip_Main_Window", "IPTIP_Main_Window", "Windows.UI.Core.CoreWindow",
        "NotifyIconOverflowWindow", "TaskListThumbnailWnd", "ForegroundStaging", "MultitaskingViewFrame",
        "XamlExplorerHostIslandWindow", "TopLevelWindowForOverflowXamlIsland", "Shell_InputSwitchTopLevelWindow",
        "DummyDWMListenerWindow", "EdgeUiInputTopWndClass", "EdgeUiInputWndClass", "ApplicationManager_ImmersiveShellWindow",
        "Windows.Internal.Shell.TabProxyWindow", "Shell_LightDismissOverlay", "SnapAssistFlyout", "Xaml_WindowedPopupClass",
    };

    /// Quantas vezes cada janela já foi movida desde a última mudança de tela: se o programa
    /// insistir em voltar para fora, desistimos dela (sem laço).
    static readonly Dictionary<IntPtr, int> movidas = new Dictionary<IntPtr, int>();
    static string areaAnterior = "";
    static DateTime zerouEm = DateTime.Now;

    static void TrazerParaDentro(IntPtr h, bool nova)
    {
        int st = GetWindowLong(h, -16), ex = GetWindowLong(h, -20);
        const int WS_EX_TOOLWINDOW = 0x80, WS_EX_TRANSPARENT = 0x20, WS_EX_NOACTIVATE = 0x08000000;
        if ((st & WS_CHILD) != 0 || IsZoomed(h)) return;
        if ((ex & (WS_EX_TRANSPARENT | WS_EX_NOACTIVATE)) != 0) return;
        // Menus, dicas e listas suspensas: janela de ferramenta sem barra de título.
        if ((ex & WS_EX_TOOLWINDOW) != 0 && (st & WS_CAPTION) != WS_CAPTION) return;
        int cloaked; // escondida pelo DWM (outra área de trabalho virtual, app suspenso)
        if (DwmGetWindowAttributeInt(h, 14, out cloaked, 4) == 0 && cloaked != 0) return;
        var classe = new StringBuilder(128);
        GetClassName(h, classe, classe.Capacity);
        if (classesIgnoradas.Contains(classe.ToString())) return;

        RECT r; if (!GetWindowRect(h, out r)) return;
        RECT v; // contorno visível (sem a borda invisível do Windows 10/11)
        if (DwmGetWindowAttribute(h, 9, out v, Marshal.SizeOf(typeof(RECT))) != 0) v = r;
        int vw = v.R - v.L, vh = v.B - v.T;
        if (vw < 24 || vh < 16) return; // janelinha auxiliar
        var mi = new MONITORINFO(); mi.cbSize = Marshal.SizeOf(typeof(MONITORINFO));
        if (!GetMonitorInfo(MonitorFromWindow(h, 2), ref mi)) return;
        var a = mi.rcWork; var m = mi.rcMonitor;
        if (v.L <= m.L && v.T <= m.T && v.R >= m.R && v.B >= m.B) return; // tela cheia de propósito

        lock (movidas)
        {
            string area = a.L + "," + a.T + "," + a.R + "," + a.B;
            // Tela mudou (outra resolução, escala, reconexão) ou passaram 10 min: começa de novo.
            if (area != areaAnterior || (DateTime.Now - zerouEm).TotalMinutes > 10)
            { movidas.Clear(); areaAnterior = area; zerouEm = DateTime.Now; }
        }

        const int tol = 4;
        if (v.L >= a.L - tol && v.T >= a.T - tol && v.R <= a.R + tol && v.B <= a.B + tol) return; // já está dentro
        if (!nova)
        {
            // Janela que o usuário já pôde ajeitar: fica onde ele pôs, mesmo saindo da tela. Só é
            // trazida se ficou fora de alcance (título acima da tela ou quase nada dela à vista).
            int iw = Math.Min(v.R, a.R) - Math.Max(v.L, a.L), ih = Math.Min(v.B, a.B) - Math.Max(v.T, a.T);
            if (v.T >= a.T - tol && iw >= Math.Min(vw, 96) && ih >= Math.Min(vh, 48)) return;
        }

        // Sendo arrastada ou redimensionada por alguém agora: não briga.
        uint pid; uint tid = GetWindowThreadProcessId(h, out pid);
        var gi = new GUITHREADINFO(); gi.cbSize = Marshal.SizeOf(typeof(GUITHREADINFO));
        if (GetGUIThreadInfo(tid, ref gi) && ((gi.flags & 0x2) != 0 || gi.moveSize == h || gi.menu != IntPtr.Zero)) return;

        lock (movidas)
        {
            int n; movidas.TryGetValue(h, out n);
            if (n >= 3) return;
            movidas[h] = n + 1;
            if (movidas.Count > 500)
            {
                var mortas = new List<IntPtr>();
                foreach (var k in movidas.Keys) if (!IsWindow(k)) mortas.Add(k);
                foreach (var k in mortas) movidas.Remove(k);
            }
        }

        int aw = a.R - a.L, ah = a.B - a.T;
        int nw = vw, nh = vh;
        bool redimensiona = (st & WS_THICKFRAME) != 0;
        if (redimensiona) { nw = Math.Min(vw, aw); nh = Math.Min(vh, ah); }
        // Cabe: encosta na borda mais próxima. Não cabe: canto superior esquerdo (título e botões
        // da esquerda à vista; o resto se alcança arrastando a janela pelo título).
        int nx = nw <= aw ? Math.Max(a.L, Math.Min(v.L, a.R - nw)) : a.L;
        int ny = nh <= ah ? Math.Max(a.T, Math.Min(v.T, a.B - nh)) : a.T;
        int x = nx - (v.L - r.L), y = ny - (v.T - r.T);
        int cx = (r.R - r.L) - (vw - nw), cy = (r.B - r.T) - (vh - nh);
        const uint SWP_NOSIZE = 0x1, SWP_NOZORDER = 0x4, SWP_NOACTIVATE = 0x10, SWP_ASYNCWINDOWPOS = 0x4000;
        uint f = SWP_NOZORDER | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS | (nw == vw && nh == vh ? SWP_NOSIZE : 0);
        bool ok = SetWindowPos(h, IntPtr.Zero, x, y, cx, cy, f);
        Log("trazida para dentro janela " + h + " '" + classe + "' de " + v.L + "," + v.T + " " + vw + "x" + vh +
            " para " + nx + "," + ny + " " + nw + "x" + nh + " area " + a.L + "," + a.T + "," + a.R + "," + a.B + (ok ? "" : " (falhou " + Marshal.GetLastWin32Error() + ")"));
    }

    /// --janelas (só para teste): ajusta janelas mesmo fora da sessão do celular.
    static bool janelasNoTeste;

    static readonly object trava = new object();
    static string ultimo = "";

    // Sem [STAThread]: quem só escuta eventos do UI Automation deve ficar em MTA (STA parada em Sleep não bombeia mensagens).
    static void Main(string[] args)
    {
        teste = Array.IndexOf(args, "--teste") >= 0;
        janelasNoTeste = teste && Array.IndexOf(args, "--janelas") >= 0;
        bool novo;
        using (var m = new Mutex(true, teste ? "Local\\PocketDeskHelperTeste" : "Local\\PocketDeskHelper", out novo))
        {
            if (!novo) return;
            // Coordenadas em pixels de verdade, iguais às da tela do celular.
            try { if (!SetProcessDpiAwarenessContext(new IntPtr(-4))) SetProcessDPIAware(); } catch { SetProcessDPIAware(); }
            Log("iniciado; sessao remota=" + (GetSystemMetrics(SM_REMOTESESSION) != 0) + " layout=" + LayoutAtivo());
            var relogio = new Timer(AjustarJanelas, null, 1000, 1000);
            Automation.AddAutomationFocusChangedEventHandler(FocoMudou);
            if (!teste) Atualizacao.Iniciar(Log);
            Thread.Sleep(Timeout.Infinite);
            GC.KeepAlive(relogio);
        }
    }

    static int geracao = 0;

    static void FocoMudou(object origem, AutomationFocusChangedEventArgs e)
    {
        if (!Remota()) return; // na tela do próprio notebook, não faz nada
        var el = origem as AutomationElement;
        string abrir = null;
        try
        {
            if (el != null && (EhTerminal(el) || Editavel(el)))
            {
                var r = el.Current.BoundingRectangle;
                abrir = string.Format("abrir {0} {1} {2} {3} {4}", (int)r.X, (int)r.Y, (int)r.Width, (int)r.Height, LayoutAtivo(el) ?? "-");
            }
        }
        catch (Exception ex) { Log("erro foco: " + ex.Message); }

        int minha;
        lock (trava) { minha = ++geracao; }
        if (abrir != null)
        {
            DesligarCapsLock();
            Mandar(abrir);
            return;
        }
        string descricao = Descrever(el);
        // Foco fora de campo: espera um pouco. Firefox, o Windows Terminal e outros passam o foco
        // por outros elementos por um instante; só fecha se continuar fora de campo de texto.
        ThreadPool.QueueUserWorkItem(_ =>
        {
            Thread.Sleep(700);
            lock (trava) { if (minha != geracao) return; }
            try
            {
                if (TerminalNaFrente()) return;
                var atual = AutomationElement.FocusedElement;
                if (atual != null && (EhTerminal(atual) || Editavel(atual))) return;
            }
            catch { return; } // sem certeza, não fecha o teclado
            Log("fora de campo: " + descricao);
            Mandar("fechar " + (LayoutAtivo() ?? "-"));
        });
    }

    static string Descrever(AutomationElement el)
    {
        try
        {
            if (el == null) return "(nada)";
            var c = el.Current;
            // Sem c.Name: título de janela e nome de arquivo podem ter dado de cliente.
            return c.ControlType.ProgrammaticName + " '" + c.ClassName + "' pid " + c.ProcessId;
        }
        catch { return "(erro)"; }
    }

    static void Mandar(string msg)
    {
        lock (trava)
        {
            // "abrir" vai sempre (você pode ter fechado o teclado e tocado no mesmo campo de novo).
            if (msg.StartsWith("fechar") && ultimo.StartsWith("fechar")) return;
            ultimo = msg;
        }
        Log("foco -> " + msg);
        ThreadPool.QueueUserWorkItem(_ => Enviar(msg));
    }

    static bool Editavel(AutomationElement el)
    {
        var c = el.Current;
        if (!c.IsEnabled || !c.IsKeyboardFocusable) return false;
        var tipo = c.ControlType;
        object p;
        if (tipo == ControlType.Edit)
        {
            if (el.TryGetCurrentPattern(ValuePattern.Pattern, out p)) return !((ValuePattern)p).Current.IsReadOnly;
            return true;
        }
        if (tipo == ControlType.Document || tipo == ControlType.ComboBox || tipo == ControlType.Custom)
        {
            if (el.TryGetCurrentPattern(ValuePattern.Pattern, out p)) return !((ValuePattern)p).Current.IsReadOnly;
        }
        return false;
    }

    // Terminal: console clássico (ConsoleWindowClass) ou Windows Terminal (janela
    // CASCADIA_HOSTING_WINDOW_CLASS, foco num Text 'TermControl'). Lá se digita: abre o teclado.
    static bool EhTerminal(AutomationElement el)
    {
        try
        {
            var c = el.Current;
            if (c.ClassName == "ConsoleWindowClass" || c.ClassName == "TermControl") return true;
            var h = new IntPtr(c.NativeWindowHandle);
            if (h == IntPtr.Zero) return TerminalNaFrente();
            return ClasseTerminal(h);
        }
        catch { return false; }
    }

    static bool TerminalNaFrente() { return ClasseTerminal(GetForegroundWindow()); }

    static bool ClasseTerminal(IntPtr h)
    {
        if (h == IntPtr.Zero) return false;
        var raiz = GetAncestor(h, 2); // GA_ROOT
        var sb = new StringBuilder(64);
        GetClassName(raiz == IntPtr.Zero ? h : raiz, sb, sb.Capacity);
        var n = sb.ToString();
        return n == "ConsoleWindowClass" || n == "CASCADIA_HOSTING_WINDOW_CLASS";
    }

    // Layout de teclado ativo na janela da frente, como KLID ("00010416" = ABNT2, "00000409" = US).
    // O app escolhe por ele a tabela de teclas. HKL 0xFxxx0416 = layout com "Layout Id" xxx no registro.
    static readonly Dictionary<int, string> klidPorId = new Dictionary<int, string>();

    static string LayoutAtivo(AutomationElement el = null)
    {
        try
        {
            IntPtr h = IntPtr.Zero;
            int pidUia = 0;
            if (el != null)
            {
                try { h = new IntPtr(el.Current.NativeWindowHandle); pidUia = el.Current.ProcessId; } catch { }
                if (h != IntPtr.Zero) { var r = GetAncestor(h, 2); if (r != IntPtr.Zero) h = r; }
            }
            if (h == IntPtr.Zero) h = GetForegroundWindow();
            if (h == IntPtr.Zero) return null;
            uint pid;
            uint tid = GetWindowThreadProcessId(h, out pid);
            var classe = new StringBuilder(64);
            GetClassName(h, classe, classe.Capacity);
            if (classe.ToString() == "ConsoleWindowClass")
            {
                // Janela de console: GetWindowThreadProcessId dá o processo CLIENTE (powershell), cujo
                // layout não muda. A thread de verdade é a do conhost (o processo que o UI Automation
                // informa) que tem a janela; ela acompanha a troca de layout (medido em 11/11/2026).
                uint real = ThreadDaJanela(pidUia, h);
                if (real != 0) tid = real;
            }
            long hkl = GetKeyboardLayout(tid).ToInt64();
            if (hkl == 0) return null;
            int dispositivo = (int)((hkl >> 16) & 0xFFFF);
            if ((dispositivo & 0xF000) != 0xF000) return dispositivo.ToString("X8");
            int id = dispositivo & 0x0FFF;
            lock (klidPorId)
            {
                string klid;
                if (klidPorId.TryGetValue(id, out klid)) return klid;
                using (var raiz = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"SYSTEM\CurrentControlSet\Control\Keyboard Layouts"))
                {
                    if (raiz == null) return null;
                    foreach (var nome in raiz.GetSubKeyNames())
                        using (var k = raiz.OpenSubKey(nome))
                        {
                            var v = k == null ? null : k.GetValue("Layout Id") as string;
                            int n;
                            if (v != null && int.TryParse(v, System.Globalization.NumberStyles.HexNumber, null, out n) && n == id)
                            { klidPorId[id] = nome.ToUpperInvariant(); return klidPorId[id]; }
                        }
                }
            }
        }
        catch (Exception ex) { Log("layout: " + ex.Message); }
        return null;
    }

    delegate bool EnumThreadProc(IntPtr h, IntPtr p);
    [DllImport("user32.dll")] static extern bool EnumThreadWindows(int tid, EnumThreadProc f, IntPtr p);

    static uint ThreadDaJanela(int pid, IntPtr janela)
    {
        if (pid <= 0) return 0;
        try
        {
            using (var p = System.Diagnostics.Process.GetProcessById(pid))
                foreach (System.Diagnostics.ProcessThread th in p.Threads)
                {
                    bool achou = false;
                    EnumThreadWindows(th.Id, (w, x) => { if (w == janela) { achou = true; return false; } return true; }, IntPtr.Zero);
                    if (achou) return (uint)th.Id;
                }
        }
        catch { }
        return 0;
    }

    // O app manda letras como teclas: com o Caps Lock da sessão ligado, sairiam trocadas.
    // O celular nunca liga o Caps Lock; se estiver ligado (ex.: veio da tela física), desliga.
    static void DesligarCapsLock()
    {
        try
        {
            if ((GetKeyState(0x14) & 1) == 0) return;
            var i = new INPUT[2];
            i[0].type = 1; i[0].ki.wVk = 0x14; i[0].ki.wScan = 0x3A;
            i[1].type = 1; i[1].ki.wVk = 0x14; i[1].ki.wScan = 0x3A; i[1].ki.dwFlags = 2; // KEYUP
            SendInput(2, i, Marshal.SizeOf(typeof(INPUT)));
            Log("caps lock estava ligado: desligado");
        }
        catch (Exception ex) { Log("caps: " + ex.Message); }
    }

    static string IpCliente()
    {
        if (teste) return "127.0.0.1";
        IntPtr buf; int bytes;
        if (!WTSQuerySessionInformationW(IntPtr.Zero, -1, WTSClientAddress, out buf, out bytes)) return null;
        try
        {
            int familia = Marshal.ReadInt32(buf);
            if (familia != 2) return null; // só IPv4 (o Tailscale dá 100.x)
            return string.Format("{0}.{1}.{2}.{3}", Marshal.ReadByte(buf, 6), Marshal.ReadByte(buf, 7),
                Marshal.ReadByte(buf, 8), Marshal.ReadByte(buf, 9));
        }
        finally { WTSFreeMemory(buf); }
    }

    static void Enviar(string msg)
    {
        try
        {
            var ip = IpCliente();
            if (string.IsNullOrEmpty(ip) || ip == "0.0.0.0") return;
            using (var c = new TcpClient())
            {
                var t = c.BeginConnect(ip, PORTA, null, null);
                if (!t.AsyncWaitHandle.WaitOne(1500)) return;
                c.EndConnect(t);
                var dados = Encoding.UTF8.GetBytes(msg + "\n");
                c.GetStream().Write(dados, 0, dados.Length);
            }
        }
        catch (Exception ex) { Log("envio falhou: " + ex.Message); }
    }
}

/// Procura versão nova do PocketDesk no GitHub: 1 min depois de abrir e depois a cada hora, mas
/// consulta no máximo uma vez a cada 12 h. Só pede a versão (User-Agent genérico, sem cookies, sem
/// dado nenhum). Havendo versão nova, pergunta; com "Sim", baixa o instalador e o executa (se o
/// PocketDesk foi instalado pelo instalador) ou abre a página de downloads. Falhou: silêncio.
static class Atualizacao
{
    public const string VERSAO = "1.5.1";
    const string PAGINA = "https://github.com/Oitalao/PocketDesk/releases/latest";
    const string API = "https://api.github.com/repos/Oitalao/PocketDesk/releases/latest";
    const string INSTALADOR = "PocketDesk-setup.exe";

    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int MessageBoxW(IntPtr h, string texto, string titulo, uint tipo);

    static Action<string> log;
    static Timer relogio;
    static int ocupado;

    static string Pasta
    {
        get
        {
            return System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PocketDesk");
        }
    }

    public static void Iniciar(Action<string> registrar)
    {
        log = registrar;
        try { foreach (var f in System.IO.Directory.GetFiles(System.IO.Path.GetTempPath(), "PocketDesk-*-setup.exe")) { try { System.IO.File.Delete(f); } catch { } } } catch { }
        relogio = new Timer(_ => Procurar(), null, 60 * 1000, 60 * 60 * 1000);
    }

    static void Procurar()
    {
        if (Interlocked.Exchange(ref ocupado, 1) == 1) return;
        try
        {
            string marca = System.IO.Path.Combine(Pasta, "atualizacao.txt");
            long t;
            if (System.IO.File.Exists(marca) && long.TryParse(System.IO.File.ReadAllText(marca).Trim(), out t) &&
                DateTime.UtcNow - new DateTime(t, DateTimeKind.Utc) < TimeSpan.FromHours(12)) return;
            System.IO.Directory.CreateDirectory(Pasta);
            System.IO.File.WriteAllText(marca, DateTime.UtcNow.Ticks.ToString());

            string j = Baixar(API, true);
            if (j == null) return;
            var mt = System.Text.RegularExpressions.Regex.Match(j, "\"tag_name\"\\s*:\\s*\"v?([0-9.]+)\"");
            Version nova, atual;
            if (!mt.Success || !Version.TryParse(mt.Groups[1].Value, out nova) || !Version.TryParse(VERSAO, out atual) || nova <= atual) return;
            string versao = mt.Groups[1].Value;
            log("atualizacao: versao nova " + versao);

            string pastaExe = System.IO.Path.GetDirectoryName(System.Reflection.Assembly.GetExecutingAssembly().Location);
            bool instalado = System.IO.File.Exists(System.IO.Path.Combine(pastaExe, "unins000.exe"));
            const uint SIM_NAO = 0x4 | 0x40 | 0x10000 | 0x40000; // MB_YESNO | MB_ICONINFORMATION | MB_SETFOREGROUND | MB_TOPMOST
            if (!instalado)
            {
                if (MessageBoxW(IntPtr.Zero, "Há uma versão nova do PocketDesk: " + versao + " (você tem a " + VERSAO + ").\n\nQuer abrir a página de downloads?",
                        "PocketDesk", SIM_NAO) == 6) Abrir(PAGINA);
                return;
            }
            if (MessageBoxW(IntPtr.Zero, "Há uma versão nova do PocketDesk: " + versao + " (você tem a " + VERSAO + ").\n\n" +
                    "Quer baixar e instalar agora? Leva um minuto e as configurações continuam as mesmas.",
                    "PocketDesk", SIM_NAO) != 6) return;
            string arq = System.IO.Path.Combine(System.IO.Path.GetTempPath(), "PocketDesk-" + versao + "-setup.exe");
            string url = "https://github.com/Oitalao/PocketDesk/releases/download/v" + versao + "/" + INSTALADOR;
            if (!BaixarArquivo(url, arq) || !Confere(arq, versao))
            {
                log("atualizacao: download falhou");
                if (MessageBoxW(IntPtr.Zero, "Não consegui baixar a atualização. Quer abrir a página de downloads para baixar por lá?",
                        "PocketDesk", SIM_NAO) == 6) Abrir(PAGINA);
                return;
            }
            log("atualizacao: instalando " + versao);
            // o instalador fecha o ajudante, troca os arquivos e o abre de novo
            System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(arq, "/SILENT /SUPPRESSMSGBOXES /NORESTART /SP-") { UseShellExecute = true });
        }
        catch (Exception ex) { if (log != null) log("atualizacao: " + ex.Message); }
        finally { Interlocked.Exchange(ref ocupado, 0); }
    }

    static System.Net.HttpWebRequest Pedido(string url)
    {
        System.Net.ServicePointManager.SecurityProtocol |= (System.Net.SecurityProtocolType)3072; // TLS 1.2
        var r = (System.Net.HttpWebRequest)System.Net.WebRequest.Create(url);
        r.UserAgent = "PocketDesk-update-check";
        r.Timeout = 20000;
        r.ReadWriteTimeout = 60000;
        r.AllowAutoRedirect = true;
        r.CookieContainer = null;
        return r;
    }

    static string Baixar(string url, bool json)
    {
        try
        {
            var r = Pedido(url);
            if (json) r.Accept = "application/vnd.github+json";
            using (var resp = r.GetResponse())
            using (var leitor = new System.IO.StreamReader(resp.GetResponseStream(), Encoding.UTF8))
                return leitor.ReadToEnd();
        }
        catch { return null; }
    }

    static bool BaixarArquivo(string url, string arq)
    {
        try
        {
            var r = Pedido(url);
            r.Timeout = 600000;
            using (var resp = r.GetResponse())
            using (var origem = resp.GetResponseStream())
            using (var destino = System.IO.File.Create(arq))
                origem.CopyTo(destino);
            if (new System.IO.FileInfo(arq).Length < 512 * 1024) { System.IO.File.Delete(arq); return false; }
            return true;
        }
        catch { try { System.IO.File.Delete(arq); } catch { } return false; }
    }

    // confere o instalador baixado com o SHA256SUMS.txt da mesma versão
    static bool Confere(string arq, string versao)
    {
        try
        {
            string somas = Baixar("https://github.com/Oitalao/PocketDesk/releases/download/v" + versao + "/SHA256SUMS.txt", false);
            if (somas == null) return false;
            string esperado = null;
            foreach (string l in somas.Split('\n'))
            {
                string[] p = l.Trim().Split(new[] { ' ', '*' }, StringSplitOptions.RemoveEmptyEntries);
                if (p.Length == 2 && p[1] == INSTALADOR) esperado = p[0].ToLowerInvariant();
            }
            if (esperado == null) return false;
            using (var sha = System.Security.Cryptography.SHA256.Create())
            using (var f = System.IO.File.OpenRead(arq))
            {
                string obtido = BitConverter.ToString(sha.ComputeHash(f)).Replace("-", "").ToLowerInvariant();
                if (obtido == esperado) return true;
            }
            log("atualizacao: soma SHA-256 nao confere");
        }
        catch { }
        try { System.IO.File.Delete(arq); } catch { }
        return false;
    }

    static void Abrir(string url)
    {
        try { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(url) { UseShellExecute = true }); } catch { }
    }
}
