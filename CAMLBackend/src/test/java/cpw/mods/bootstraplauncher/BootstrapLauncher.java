package cpw.mods.bootstraplauncher;

public final class BootstrapLauncher {
    private BootstrapLauncher() {
    }

    public static void main(String[] args) {
        System.out.println("loader-smoke="
                + System.getProperty("caml.loader.smoke", "forge-family"));
        System.out.println("loader-smoke-args=" + String.join("|", args));
    }
}
