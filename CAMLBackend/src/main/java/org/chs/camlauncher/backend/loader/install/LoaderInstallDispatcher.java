package org.chs.camlauncher.backend.loader.install;

import org.chs.camlauncher.backend.download.DownloadCancellationToken;
import org.chs.camlauncher.backend.download.DownloadListener;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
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
                null, listener, token, Optional.empty()).installed();
    }

    public InstalledVersion installNew(InstallRequest request, DownloadTaskSnapshot snapshot,
            DownloadListener listener, DownloadCancellationToken token)
            throws IOException, InterruptedException {
        return installNew(request, VersionIsolationMode.FULL, snapshot, listener, token);
    }

    public InstalledVersion installNew(InstallRequest request, VersionIsolationMode isolationMode,
            DownloadTaskSnapshot snapshot, DownloadListener listener,
            DownloadCancellationToken token) throws IOException, InterruptedException {
        return dispatch(request, Objects.requireNonNull(isolationMode, "isolationMode"),
                Objects.requireNonNull(snapshot, "snapshot"), listener, token,
                Optional.empty()).installed();
    }

    public Result installStaged(InstallRequest request, DownloadListener listener,
            DownloadCancellationToken token, SharedLibraryTransaction transaction)
            throws IOException, InterruptedException {
        return installStagedInternal(request, null, listener, token, transaction);
    }

    public Result installStaged(InstallRequest request, DownloadTaskSnapshot snapshot,
            DownloadListener listener, DownloadCancellationToken token,
            SharedLibraryTransaction transaction) throws IOException, InterruptedException {
        Objects.requireNonNull(snapshot, "snapshot");
        return installStagedInternal(request, snapshot, listener, token, transaction);
    }

    private Result installStagedInternal(InstallRequest request, DownloadTaskSnapshot snapshot,
            DownloadListener listener, DownloadCancellationToken token,
            SharedLibraryTransaction transaction) throws IOException, InterruptedException {
        Objects.requireNonNull(transaction, "transaction");
        Path root = request.gameDirectory().toAbsolutePath().normalize().resolve("libraries");
        if (SharedLibraryTransaction.current(root) != transaction) {
            throw new IllegalStateException("active library transaction required");
        }
        if (!InstanceInstallLock.isHeldByCurrentThread(request.gameDirectory(), request.instanceId().value())
                || !InstanceInstallLock.isHeldByCurrentThread(request.gameDirectory(), request.gameVersion())) {
            throw new IllegalStateException("staged instance and base version locks required");
        }
        return dispatch(request, VersionIsolationMode.FULL, snapshot, listener, token,
                Optional.of(transaction));
    }

    private Result dispatch(InstallRequest request, VersionIsolationMode isolationMode,
            DownloadTaskSnapshot snapshot, DownloadListener listener, DownloadCancellationToken token,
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
                yield new Result("Vanilla", snapshot == null
                        ? vanilla.install(game, id, dir, manifestUri, manifestCacheFile,
                                listener, token)
                        : vanilla.install(game, id, dir, manifestUri, manifestCacheFile,
                                snapshot, listener, token));
            }
            case LoaderSpec.Fabric f -> new Result("Fabric",
                    installFabric(request, f, snapshot, listener, token, tx));
            case LoaderSpec.Quilt q -> new Result("Quilt",
                    installQuilt(request, q, snapshot, listener, token, tx));
            case LoaderSpec.Forge f -> {
                if (f.optiFine().isPresent()) {
                    if (tx.isPresent() || optiFine.isEmpty()) {
                        throw new BackendException(BackendError.of(
                                "modpack.error.unsupportedLoader", "OptiFine"));
                    }
                    OptiFineInstaller opti = optiFine.orElseThrow();
                    yield new Result("Forge + OptiFine", snapshot == null
                            ? opti.install(game, id, f.version(), f.optiFine().orElseThrow(),
                                    dir, listener, token, isolationMode)
                            : opti.install(game, id, f.version(), f.optiFine().orElseThrow(),
                                    dir, isolationMode, snapshot, listener, token));
                }
                yield new Result("Forge", external(tx.isPresent() ? "forge" : "Forge",
                        request, f.version().installerUri(), snapshot, listener, token, tx));
            }
            case LoaderSpec.OptiFine o -> {
                if (tx.isPresent() || optiFine.isEmpty()) {
                    throw new BackendException(BackendError.of(
                            "modpack.error.unsupportedLoader", "OptiFine"));
                }
                OptiFineInstaller opti = optiFine.orElseThrow();
                yield new Result("OptiFine", snapshot == null
                        ? opti.installStandalone(game, id, o.version(), dir, listener, token)
                        : opti.installStandalone(game, id, o.version(), dir, snapshot,
                                listener, token));
            }
            case LoaderSpec.NeoForge n -> new Result("NeoForge",
                    external(tx.isPresent() ? "neoforge" : "NeoForge",
                            request, n.version().installerUri(), snapshot, listener, token, tx));
        };
    }

    private InstalledVersion installFabric(InstallRequest request, LoaderSpec.Fabric f,
            DownloadTaskSnapshot snapshot, DownloadListener listener,
            DownloadCancellationToken token, Optional<SharedLibraryTransaction> tx)
            throws IOException, InterruptedException {
        String game = request.gameVersion();
        String id = request.instanceId().value();
        Path dir = request.gameDirectory();
        if (tx.isPresent()) {
            SharedLibraryTransaction transaction = tx.orElseThrow();
            return snapshot == null
                    ? fabric.install(game, id, f.loaderVersion(), f.api().orElse(null),
                            dir, listener, token, transaction)
                    : fabric.install(game, id, f.loaderVersion(), f.api().orElse(null),
                            dir, snapshot, listener, token, transaction);
        }
        return snapshot == null
                ? fabric.install(game, id, f.loaderVersion(), f.api().orElse(null),
                        dir, listener, token)
                : fabric.install(game, id, f.loaderVersion(), f.api().orElse(null),
                        dir, snapshot, listener, token);
    }

    private InstalledVersion installQuilt(InstallRequest request, LoaderSpec.Quilt q,
            DownloadTaskSnapshot snapshot, DownloadListener listener,
            DownloadCancellationToken token, Optional<SharedLibraryTransaction> tx)
            throws IOException, InterruptedException {
        String game = request.gameVersion();
        String id = request.instanceId().value();
        Path dir = request.gameDirectory();
        if (tx.isPresent()) {
            SharedLibraryTransaction transaction = tx.orElseThrow();
            return snapshot == null
                    ? quilt.install(game, id, q.loaderVersion(), q.api().orElse(null),
                            dir, listener, token, transaction)
                    : quilt.install(game, id, q.loaderVersion(), q.api().orElse(null),
                            dir, snapshot, listener, token, transaction);
        }
        return snapshot == null
                ? quilt.install(game, id, q.loaderVersion(), q.api().orElse(null),
                        dir, listener, token)
                : quilt.install(game, id, q.loaderVersion(), q.api().orElse(null),
                        dir, snapshot, listener, token);
    }

    private InstalledVersion external(String name, InstallRequest request, URI uri,
            DownloadTaskSnapshot snapshot,
            DownloadListener listener, DownloadCancellationToken token,
            Optional<SharedLibraryTransaction> tx) throws IOException, InterruptedException {
        String game = request.gameVersion();
        String id = request.instanceId().value();
        Path dir = request.gameDirectory();
        if (tx.isPresent()) {
            SharedLibraryTransaction transaction = tx.orElseThrow();
            return snapshot == null
                    ? external.install(name, game, id, uri, dir, listener, token, transaction)
                    : external.install(name, game, id, uri, dir, snapshot, listener, token,
                            transaction);
        }
        return snapshot == null
                ? external.install(name, game, id, uri, dir, listener, token)
                : external.install(name, game, id, uri, dir, snapshot, listener, token);
    }
}
