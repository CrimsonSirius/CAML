package org.chs.camlauncher.backend.launch;

public final class FakeGameMain {
    private FakeGameMain() {
    }

    public static void main(String[] args) throws InterruptedException {
        System.out.println("fake-game-hello");
        System.out.println("fake-game-user-dir=" + System.getProperty("user.dir"));
        if (Boolean.getBoolean("caml.test.sleep")) {
            Thread.sleep(60_000);
        }
        System.exit(5);
    }
}
