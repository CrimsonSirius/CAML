package org.chs.camlauncher.front.view.download;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.apache.logging.log4j.LogManager;
import org.chs.camlauncher.backend.download.DownloadTaskSnapshot;
import org.chs.camlauncher.backend.error.BackendRuntimeException;
import org.chs.camlauncher.backend.instance.name.InstanceId;
import org.chs.camlauncher.backend.loader.install.InstallRequest;
import org.chs.camlauncher.backend.metadata.model.VersionManifest;
import org.chs.camlauncher.front.text.ErrorText;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.PageLifecycle;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.viewmodel.download.DownloadCategory;
import org.chs.camlauncher.front.viewmodel.download.DownloadsViewModel;
import org.chs.camlauncher.ui.control.CamlButton;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 选择版本后的下载设置页：实例名、版本信息和加载器选择。
 */
public final class DownloadVersionSetupView extends VBox implements PageLifecycle {
    private final Label statusLabel = new Label(UiText.tr("download.setup.status.idle"));
    private final CamlButton downloadButton;
    private final DownloadInstanceNameField instanceName;
    private final DownloadLoaderSelectors loaderSelectors;
    private final VersionManifest.Version version;
    private final LaunchSettings launchSettings;
    private final Consumer<PendingInstallConfirmation> onStartInstall;
    private final Consumer<PendingInstallConfirmation> onConfirmationInvalidated;
    private long selectionEpoch;
    private PendingInstallConfirmation pendingConfirmation;
    private boolean disposed;

    public DownloadVersionSetupView(VersionManifest.Version version, DownloadsViewModel controller,
                                    LaunchSettings launchSettings,
                                    Consumer<InstallRequest> onStartDownload) {
        this(version, controller, launchSettings,
                confirmation -> {
                    if (confirmation.tryClaimSubmission()) {
                        onStartDownload.accept(confirmation.request());
                    }
                },
                confirmation -> {
                });
    }

    DownloadVersionSetupView(VersionManifest.Version version, DownloadsViewModel controller,
                             LaunchSettings launchSettings,
                             Consumer<PendingInstallConfirmation> onStartInstall,
                             Consumer<PendingInstallConfirmation> onConfirmationInvalidated) {
        this.version = version;
        this.launchSettings = launchSettings;
        this.onStartInstall = Objects.requireNonNull(onStartInstall, "onStartInstall");
        this.onConfirmationInvalidated = onConfirmationInvalidated == null
                ? confirmation -> {
                }
                : onConfirmationInvalidated;
        getStyleClass().add("app-download-setup-page");
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        setFocusTraversable(true);

        downloadButton = CamlButton.filled(UiText.tr("download.setup.download"));
        downloadButton.getStyleClass().add("app-download-primary-button");
        downloadButton.setMaxWidth(Double.MAX_VALUE);
        downloadButton.setDisable(true);
        downloadButton.setOnAction(event -> startDownload());

        String date = ViewSupport.releaseDate(version.releaseTime());
        String versionInfo = date.isBlank()
                ? UiText.tr("download.setup.versionInfo",
                version.id(), DownloadCategory.labelOfType(version.type()))
                : UiText.tr("download.setup.versionInfoWithDate",
                version.id(), DownloadCategory.labelOfType(version.type()), date);
        HBox versionInfoBar = DownloadSetupUi.optionBar(
                UiText.tr("download.setup.option.versionInfo"),
                DownloadSetupUi.valueLabel(versionInfo));

        loaderSelectors = new DownloadLoaderSelectors(version.id(), controller, versionInfoBar,
                this::onLoaderAutoName, this::onLoaderSelectionChanged, this::showStatus);

        instanceName = new DownloadInstanceNameField(version.id(), version.id(), controller,
                launchSettings,
                loaderSelectors::hasLoaderSelected,
                available -> downloadButton.setDisable(!available),
                this::invalidateSelection);

        Label nameLabel = new Label(UiText.tr("download.setup.instanceName"));
        nameLabel.getStyleClass().add("app-download-option-title");
        HBox nameRow = new HBox(nameLabel, instanceName.input());
        nameRow.getStyleClass().add("app-download-setup-name-row");
        nameRow.setAlignment(Pos.TOP_LEFT);

        statusLabel.getStyleClass().addAll("caml-body-small", "field-hint");
        statusLabel.setWrapText(true);

        getChildren().addAll(
                nameRow,
                DownloadSetupUi.createOptionsScroll(loaderSelectors.options()),
                statusLabel,
                downloadButton);
    }

    public static ScrollPane createOptionsScroll(VBox options) {
        return DownloadSetupUi.createOptionsScroll(options);
    }

    public void refreshLoaderVersions() {
        if (disposed) {
            return;
        }
        invalidateSelection();
        loaderSelectors.refresh();
    }

    DownloadLoaderSelectors loaderSelectors() {
        return loaderSelectors;
    }

    DownloadInstanceNameField instanceNameField() {
        return instanceName;
    }

    String statusText() {
        return statusLabel.getText();
    }

    boolean isConfirmationCurrent(PendingInstallConfirmation confirmation) {
        return confirmation != null
                && !disposed
                && pendingConfirmation == confirmation
                && confirmation.isActive();
    }

    boolean validateConfirmation(PendingInstallConfirmation confirmation,
                                 DownloadTaskSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (!isConfirmationCurrent(confirmation)
                || selectionEpoch != confirmation.selectionEpoch()
                || confirmation.sourceRevision() != snapshot.sourceRevision()) {
            return false;
        }
        InstallRequest request = confirmation.request();
        Path gameDirectory = launchSettings.gameDirectory();
        if (gameDirectory == null) {
            return false;
        }
        String instanceId = instanceName.text().trim();
        return instanceId.equals(request.instanceId().value())
                && instanceName.availableName().equals(request.instanceId().value())
                && gameDirectory.toAbsolutePath().normalize().equals(
                        request.gameDirectory().toAbsolutePath().normalize())
                && loaderSelectors.selectedLoader().equals(request.loader());
    }

    void cancelConfirmation(PendingInstallConfirmation confirmation) {
        if (confirmation == null || !confirmation.isActive()) {
            return;
        }
        if (pendingConfirmation == confirmation) {
            pendingConfirmation = null;
        }
        if (confirmation.cancel()) {
            onConfirmationInvalidated.accept(confirmation);
        }
    }

    void finishConfirmation(PendingInstallConfirmation confirmation) {
        if (pendingConfirmation == confirmation) {
            pendingConfirmation = null;
        }
    }

    void showSelectionExpired() {
        if (!disposed) {
            showStatus(UiText.tr("download.setup.selectionExpired"), true);
        }
    }

    void showInstallError(String message) {
        if (!disposed) {
            showStatus(message, true);
        }
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        invalidateSelection();
        instanceName.dispose();
        loaderSelectors.dispose();
    }

    private void startDownload() {
        if (disposed) {
            return;
        }
        Path gameDirectory = launchSettings.gameDirectory();
        String instanceId = instanceName.text().trim();
        if (!instanceId.equals(instanceName.availableName())) {
            showStatus(UiText.tr("download.setup.nameNotChecked"), true);
            return;
        }
        if (gameDirectory == null) {
            showStatus(UiText.tr("download.setup.noGameDirectoryLong"), true);
            return;
        }

        InstallRequest request;
        try {
            request = new InstallRequest(version.id(), InstanceId.of(instanceId),
                    gameDirectory, loaderSelectors.selectedLoader());
        } catch (BackendRuntimeException | IllegalArgumentException e) {
            LogManager.getLogger(DownloadVersionSetupView.class).warn("无法创建安装请求", e);
            showStatus(ErrorText.translate(e), true);
            return;
        }
        PendingInstallConfirmation existing = pendingConfirmation;
        if (existing != null && existing.isActive()) {
            if (existing.request().equals(request)
                    && existing.selectionEpoch() == selectionEpoch
                    && existing.sourceRevision() == loaderSelectors.batchSourceRevision()) {
                return;
            }
            invalidatePendingConfirmation();
        }
        PendingInstallConfirmation confirmation = new PendingInstallConfirmation(
                request, selectionEpoch, loaderSelectors.batchSourceRevision());
        pendingConfirmation = confirmation;
        onStartInstall.accept(confirmation);
    }

    private void onLoaderAutoName(String name) {
        if (instanceName != null) {
            instanceName.autoUpdate(name);
        }
    }

    private void onLoaderSelectionChanged() {
        if (disposed) {
            return;
        }
        invalidateSelection();
        if (instanceName != null) {
            instanceName.scheduleCheck();
        }
    }

    private void invalidateSelection() {
        selectionEpoch++;
        invalidatePendingConfirmation();
    }

    private void invalidatePendingConfirmation() {
        PendingInstallConfirmation current = pendingConfirmation;
        pendingConfirmation = null;
        if (current != null && current.cancel()) {
            onConfirmationInvalidated.accept(current);
        }
    }

    private void showStatus(String text, boolean error) {
        ViewSupport.showStatus(statusLabel, text, error);
    }
}
