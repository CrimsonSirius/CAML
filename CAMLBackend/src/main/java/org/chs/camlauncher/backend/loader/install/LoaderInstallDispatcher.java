package org.chs.camlauncher.backend.loader.install;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.error.BackendError;
import org.chs.camlauncher.backend.error.BackendException;
import org.chs.camlauncher.backend.instance.install.InstalledVersion;
import org.chs.camlauncher.backend.instance.install.InstanceInstallLock;
import org.chs.camlauncher.backend.instance.install.SharedLibraryTransaction;
import org.chs.camlauncher.backend.instance.install.VersionInstaller;
import org.chs.camlauncher.backend.instance.layout.VersionIsolationMode;
import org.chs.camlauncher.backend.instance.name.InstanceNameRules;
import org.chs.camlauncher.backend.loader.ExternalLoaderInstaller;
import org.chs.camlauncher.backend.loader.fabric.FabricInstaller;
import org.chs.camlauncher.backend.loader.optifine.OptiFineInstaller;
import org.chs.camlauncher.backend.loader.quilt.QuiltInstaller;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/** 复用已有安装器。锁、提交与回滚仍由原安装器或整合包外层持有。 */
public final class LoaderInstallDispatcher {
    private final VersionInstaller vanilla;
    private final FabricInstaller fabric;
    private final QuiltInstaller quilt;
    private final ExternalLoaderInstaller external;
    private final Optional<OptiFineInstaller> optiFine;
    private final URI manifestUri;
    private final Path manifestCacheFile;

    public LoaderInstallDispatcher(VersionInstaller vanilla, FabricInstaller fabric,
            QuiltInstaller quilt, ExternalLoaderInstaller external,
            Optional<OptiFineInstaller> optiFine, URI manifestUri, Path manifestCacheFile) {
        this.vanilla = Objects.requireNonNull(vanilla);
        this.fabric = Objects.requireNonNull(fabric);
        this.quilt = Objects.requireNonNull(quilt);
        this.external = Objects.requireNonNull(external);
        this.optiFine = Objects.requireNonNull(optiFine);
        this.manifestUri = Objects.requireNonNull(manifestUri);
        this.manifestCacheFile = Objects.requireNonNull(manifestCacheFile);
    }

    public record Result(String loaderName, InstalledVersion installed) {}

    public InstalledVersion installNew(InstallRequest request, DownloadListener listener,
            DownloadCancellationToken token) throws IOException, InterruptedException {
        return installNew(request, VersionIsolationMode.FULL, listener, token);
    }

    public InstalledVersion installNew(InstallRequest request, VersionIsolationMode isolationMode,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return dispatch(request, Objects.requireNonNull(isolationMode, "isolationMode"),
                listener, token, Optional.empty()).installed();
    }

    public Result installStaged(InstallRequest request, DownloadListener listener,
            DownloadCancellationToken token, SharedLibraryTransaction transaction)
            throws IOException, InterruptedException {
        Objects.requireNonNull(transaction, "transaction");
        Path root = request.gameDirectory().toAbsolutePath().normalize().resolve("libraries");
        if (SharedLibraryTransaction.current(root) != transaction) {
            throw new IllegalStateException("active library transaction required");
        }
        if (!InstanceInstallLock.isHeldByCurrentThread(request.gameDirectory(), request.instanceId().value())
                || !InstanceInstallLock.isHeldByCurrentThread(request.gameDirectory(), request.gameVersion())) {
            throw new IllegalStateException("staged instance and base version locks required");
        }
        return dispatch(request, VersionIsolationMode.FULL, listener, token,
                Optional.of(transaction));
    }

    private Result dispatch(InstallRequest request, VersionIsolationMode isolationMode,
            DownloadListener listener, DownloadCancellationToken token,
            Optional<SharedLibraryTransaction> tx)
            throws IOException, InterruptedException {
        Objects.requireNonNull(token, "token").throwIfCancelled();
        String game = request.gameVersion();
        String id = request.instanceId().value();
        Path dir = request.gameDirectory();
        return switch (request.loader()) {
            case LoaderSpec.Vanilla v -> {
                if (tx.isEmpty()) {
                    InstanceNameRules.ensureNewInstance(dir, id);
                }
                // VersionInstaller 会在本线程复用外层事务，没有显式事务重载。
                yield new Result("Vanilla", vanilla.install(game, id, dir, manifestUri,
                        manifestCacheFile, listener, token));
            }
            case LoaderSpec.Fabric f -> new Result("Fabric", tx.isPresent()
                    ? fabric.install(game, id, f.loaderVersion(), f.api().orElse(null),
                            dir, listener, token, tx.orElseThrow())
                    : fabric.install(game, id, f.loaderVersion(), f.api().orElse(null),
                            dir, listener, token));
            case LoaderSpec.Quilt q -> new Result("Quilt", tx.isPresent()
                    ? quilt.install(game, id, q.loaderVersion(), q.api().orElse(null),
                            dir, listener, token, tx.orElseThrow())
                    : quilt.install(game, id, q.loaderVersion(), q.api().orElse(null),
                            dir, listener, token));
            case LoaderSpec.Forge f -> {
                if (f.optiFine().isPresent()) {
                    if (tx.isPresent() || optiFine.isEmpty()) {
                        throw new BackendException(BackendError.of(
                                "modpack.error.unsupportedLoader", "OptiFine"));
                    }
                    yield new Result("Forge + OptiFine", optiFine.orElseThrow().install(
                            game, id, f.version(), f.optiFine().orElseThrow(), dir, listener, token,
                            isolationMode));
                }
                yield new Result("Forge", external(tx.isPresent() ? "forge" : "Forge",
                        request, f.version().installerUri(), listener, token, tx));
            }
            case LoaderSpec.OptiFine o -> {
                if (tx.isPresent() || optiFine.isEmpty()) {
                    throw new BackendException(BackendError.of(
                            "modpack.error.unsupportedLoader", "OptiFine"));
                }
                yield new Result("OptiFine", optiFine.orElseThrow().installStandalone(
                        game, id, o.version(), dir, listener, token));
            }
            case LoaderSpec.NeoForge n -> new Result("NeoForge",
                    external(tx.isPresent() ? "neoforge" : "NeoForge",
                            request, n.version().installerUri(), listener, token, tx));
        };
    }

    private InstalledVersion external(String name, InstallRequest request, URI uri,
            DownloadListener listener, DownloadCancellationToken token,
            Optional<SharedLibraryTransaction> tx) throws IOException, InterruptedException {
        String game = request.gameVersion();
        String id = request.instanceId().value();
        Path dir = request.gameDirectory();
        return tx.isPresent()
                ? external.install(name, game, id, uri, dir, listener, token, tx.orElseThrow())
                : external.install(name, game, id, uri, dir, listener, token);
    }
}
