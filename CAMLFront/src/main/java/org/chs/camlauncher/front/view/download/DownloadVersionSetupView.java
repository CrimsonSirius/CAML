package org.chs.camlauncher.front.view.download;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.apache.logging.log4j.LogManager;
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
    private final Consumer<InstallRequest> onStartDownload;
    private long selectionEpoch;
    private InstallRequest pendingRequest;
    private long pendingRequestEpoch;

    public DownloadVersionSetupView(VersionManifest.Version version, DownloadsViewModel controller,
                                    LaunchSettings launchSettings,
                                    Consumer<InstallRequest> onStartDownload) {
        this.version = version;
        this.launchSettings = launchSettings;
        this.onStartDownload = onStartDownload;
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
                available -> downloadButton.setDisable(!available));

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
        selectionEpoch++;
        loaderSelectors.refresh();
    }

    boolean confirmPendingRequest(InstallRequest request) {
        if (request != pendingRequest
                || selectionEpoch != pendingRequestEpoch
                || !instanceName.text().trim().equals(request.instanceId().value())) {
            showStatus(UiText.tr("download.setup.selectionExpired"), true);
            return false;
        }
        return true;
    }

    @Override
    public void dispose() {
        instanceName.dispose();
        loaderSelectors.dispose();
    }

    private void startDownload() {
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
        pendingRequest = request;
        pendingRequestEpoch = selectionEpoch;
        onStartDownload.accept(request);
    }

    private void onLoaderAutoName(String name) {
        if (instanceName != null) {
            instanceName.autoUpdate(name);
        }
    }

    private void onLoaderSelectionChanged() {
        selectionEpoch++;
        if (instanceName != null) {
            instanceName.scheduleCheck();
        }
    }

    private void showStatus(String text, boolean error) {
        ViewSupport.showStatus(statusLabel, text, error);
    }
}
