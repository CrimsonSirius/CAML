package org.chs.camlauncher.backend.auth.store;

import org.chs.camlauncher.backend.auth.AccountType;
import org.chs.camlauncher.backend.json.JsonService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 账号文件与密钥损坏时的恢复行为。 */
class AccountStoreRecoveryTest {
    @TempDir
    Path dataDirectory;

    @Test
    void quarantinesCorruptAccountFileInsteadOfOverwritingIt() throws Exception {
        AccountStore store = new AccountStore(dataDirectory, new JsonService());
        Path accountsFile = store.accountsFile();
        Files.createDirectories(accountsFile.getParent());
        // 写入截断的 JSON，模拟磁盘写一半或用户手工改坏。
        String corrupt = "{\"version\":1,\"accounts\":[{\"id\":\"offline:abc\"";
        Files.writeString(accountsFile, corrupt, StandardCharsets.UTF_8);

        assertEquals(List.of(), store.load(), "损坏文件应按空列表处理，不抛错");
        assertFalse(Files.exists(accountsFile), "损坏文件应被改名隔离");

        Path backup = singleCorruptBackup(accountsFile.getParent());
        assertEquals(corrupt, Files.readString(backup, StandardCharsets.UTF_8),
                "备份必须保留原始内容，便于用户手动抢救");

        // 之后的写入才会创建新文件，不会影响备份。
        store.upsert(offlineAccount("offline:def", "Steve"));
        assertEquals(1, store.load().size());
        assertEquals(corrupt, Files.readString(backup, StandardCharsets.UTF_8));
    }

    @Test
    void stillLoadsAccountsWhenFileIsValid() throws Exception {
        AccountStore store = new AccountStore(dataDirectory, new JsonService());
        store.upsert(offlineAccount("offline:abc", "Alex"));
        store.upsert(offlineAccount("offline:def", "Steve"));

        assertEquals(2, store.load().size());
        assertTrue(Files.exists(store.accountsFile()));
        assertTrue(noCorruptBackup(store.accountsFile().getParent()),
                "正常文件不应触发隔离");
    }

    @Test
    void regeneratesSecretKeyWhenItIsDamaged() throws Exception {
        AccountStore store = new AccountStore(dataDirectory, new JsonService());
        Path keyFile = dataDirectory.resolve("accounts").resolve("secret.key");
        Files.createDirectories(keyFile.getParent());
        // 长度不对的密钥：历史实现会让所有保存动作永久失败。
        byte[] broken = new byte[]{1, 2, 3};
        Files.write(keyFile, broken);

        // 带 token 的账号才会真正触发密钥生成与加密路径。
        StoredAccount account = tokenAccount("yggdrasil:abc", "Steve");
        store.upsert(account);

        assertEquals(1, store.load().size(), "密钥重建后仍应能正常读写账号");
        assertEquals(32, Files.size(keyFile), "应生成新的 32 字节密钥");
        Path backup = singleCorruptBackup(keyFile.getParent());
        assertEquals(3, Files.size(backup));
        assertEquals("access-token", store.find(account.id()).orElseThrow().accessToken(),
                "重建密钥后新写入的 token 必须能解密");
    }

    private static StoredAccount offlineAccount(String id, String name) {
        return new StoredAccount(id, AccountType.OFFLINE, name, "uuid-" + id, "", "", "", "");
    }

    private static StoredAccount tokenAccount(String id, String name) {
        return new StoredAccount(id, AccountType.YGGDRASIL, name, "uuid-" + id,
                "https://example.com/api/yggdrasil", "Example", "access-token", "client-token");
    }

    private static Path singleCorruptBackup(Path directory) throws Exception {
        try (Stream<Path> stream = Files.list(directory)) {
            List<Path> backups = stream
                    .filter(path -> path.getFileName().toString().contains(".corrupt-"))
                    .toList();
            assertEquals(1, backups.size(), "应当只有一个隔离备份：" + backups);
            return backups.get(0);
        }
    }

    private static boolean noCorruptBackup(Path directory) throws Exception {
        try (Stream<Path> stream = Files.list(directory)) {
            return stream.noneMatch(path -> path.getFileName().toString().contains(".corrupt-"));
        }
    }
}
