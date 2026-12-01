package net.fabricmc.loader.impl.launch.knot;

public final class KnotClient {
    private KnotClient() {
    }

    public static void main(String[] args) {
        System.out.println("loader-smoke="
                + System.getProperty("caml.loader.smoke", "fabric"));
        System.out.println("loader-smoke-args=" + String.join("|", args));
    }
}
