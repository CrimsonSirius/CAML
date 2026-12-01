package net.minecraft.launchwrapper;

public final class Launch {
    private Launch() {
    }

    public static void main(String[] args) {
        System.out.println("loader-smoke="
                + System.getProperty("caml.loader.smoke", "optifine"));
        System.out.println("loader-smoke-args=" + String.join("|", args));
    }
}
