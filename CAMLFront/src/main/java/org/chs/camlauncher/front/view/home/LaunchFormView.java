package org.chs.camlauncher.front.view.home;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import org.chs.camlauncher.backend.auth.AccountSummary;
import org.chs.camlauncher.backend.instance.layout.GameDirectoryInfo;
import org.chs.camlauncher.backend.runtime.model.JavaCompatibilityCheck;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.front.viewmodel.home.HomeViewModel;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.viewmodel.LaunchSettings;
import org.chs.camlauncher.front.view.common.MinecraftVersionComparator;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.view.common.ViewSubscriptions;
import org.chs.camlauncher.ui.control.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 主页左侧的启动表单与启动交互。
 */
public final class LaunchFormView extends BorderPane {
    private final HomeViewModel controller;
    private final AccountViewModel accountController;
    private final LaunchSettings launchSettings;
    private final Runnable onLaunchStarted;
    private final Consumer<Node> showOverlay;
    private final Runnable hideOverlay;

    private final Label instanceLabel;
    private final Label gameLocationLabel;
    private final Label saveLocationLabel;
    private final CamlTextField usernameField;
    private final CamlComboBox<String> accountBox;
    private final Label managedUsernameHint = new Label();
    private final CamlButton launchBtn;
    private final Label statusLabel;
    private final ViewSubscriptions subscriptions = new ViewSubscriptions();

    private javafx.scene.Node usernameFieldRow;
    private List<AccountSummary> accounts = List.of();
    private String defaultAccountId;
    private String shownJavaWarningSessionId;
    private boolean disposed;

    public LaunchFormView(HomeViewModel controller, AccountViewModel accountController,
                          LaunchSettings launchSettings, Runnable onLaunchStarted,
                          Runnable onChooseInstance, Runnable onManageInstances,
                          Runnable onManageAccounts, Consumer<Node> showOverlay, Runnable hideOverlay) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.accountController = Objects.requireNonNull(accountController, "accountController");
        this.launchSettings = Objects.requireNonNull(launchSettings, "launchSettings");
        this.onLaunchStarted = Objects.requireNonNull(onLaunchStarted, "onLaunchStarted");
        this.showOverlay = Objects.requireNonNull(showOverlay, "showOverlay");
        this.hideOverlay = Objects.requireNonNull(hideOverlay, "hideOverlay");

        getStyleClass().add("app-form-pane");

        instanceLabel = new Label();
        instanceLabel.getStyleClass().add("app-home-instance-title");
        instanceLabel.setWrapText(true);

        gameLocationLabel = new Label();
        gameLocationLabel.getStyleClass().addAll(
                "app-instance-info-detail", "app-home-meta");
        gameLocationLabel.setWrapText(true);

        saveLocationLabel = new Label();
        saveLocationLabel.getStyleClass().addAll(
                "app-instance-info-detail", "app-home-meta");
        saveLocationLabel.setWrapText(true);

        accountBox = new CamlComboBox<>();
        accountBox.setMaxWidth(Double.MAX_VALUE);
        accountBox.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(String value) {
                return AccountChoice.label(value == null ? AccountChoice.DEFAULT : value, accounts);
            }

            @Override
            public String fromString(String value) {
                return accountBox.getItems().stream()
                        .filter(item -> toString(item).equals(value))
                        .findFirst()
                        .orElse(AccountChoice.DEFAULT);
            }
        });

        usernameField = new CamlTextField("player");
        usernameField.setMaxWidth(Double.MAX_VALUE);
        usernameField.textProperty().bindBidirectional(launchSettings.offlineUsernameProperty());

        statusLabel = new Label();
        statusLabel.getStyleClass().addAll("caml-label-large", "status-ready");
        statusLabel.setWrapText(true);
        statusLabel.setVisible(false);
        statusLabel.setManaged(false);

        launchBtn = CamlButton.filled(UiText.tr("home.launch"))
                .withGraphic(new CamlIcon(CamlIcon.Glyph.PLAY, 20));
        launchBtn.getStyleClass().add("app-launch-button");
        launchBtn.setMaxWidth(Double.MAX_VALUE);
        launchBtn.setDefaultButton(true);

        buildLayout(onChooseInstance, onManageInstances, onManageAccounts);
        wireController();
        initializeDefaults();
        refreshAccounts();
    }

    private void buildLayout(Runnable onChooseInstance, Runnable onManageInstances,
                             Runnable onManageAccounts) {
        StackPane heroIcon = new StackPane(new CamlIcon(CamlIcon.Glyph.GRID, 32));
        heroIcon.getStyleClass().add("app-home-hero-icon");

        VBox heroCopy = new VBox(instanceLabel, gameLocationLabel, saveLocationLabel);
        heroCopy.getStyleClass().add("app-home-hero-copy");
        HBox.setHgrow(heroCopy, Priority.ALWAYS);

        HBox heroHeader = new HBox(heroIcon, heroCopy);
        heroHeader.setAlignment(Pos.CENTER_LEFT);
        heroHeader.getStyleClass().add("app-home-hero-header");

        VBox instanceInfo = new VBox(heroHeader);
        instanceInfo.getStyleClass().add("app-home-hero");
        instanceInfo.setMaxWidth(Double.MAX_VALUE);

        CamlButton manageAccountsButton = CamlButton.outlined(UiText.tr("home.manageAccounts"))
                .withGraphic(new CamlIcon(CamlIcon.Glyph.ACCOUNT));
        manageAccountsButton.setMinWidth(0);
        manageAccountsButton.setOnAction(event -> onManageAccounts.run());

        HBox accountRow = new HBox(accountBox, manageAccountsButton);
        accountRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(accountBox, Priority.ALWAYS);

        // 离线用户名只在“离线用户名”模式下有意义；选择账号时整行隐藏，
        // 改显示一行说明，避免用户误以为这里填的昵称会生效。
        usernameFieldRow = ViewSupport.buildField(UiText.tr("home.username"), usernameField, null);
        managedUsernameHint.getStyleClass().addAll("caml-body-small", "caml-on-surface-muted");
        managedUsernameHint.setWrapText(true);
        managedUsernameHint.setVisible(false);
        managedUsernameHint.setManaged(false);

        VBox fields = new VBox(
                instanceInfo,
                ViewSupport.buildField(UiText.tr("home.account"), accountRow, null),
                usernameFieldRow,
                managedUsernameHint
        );
        fields.getStyleClass().add("app-fields");

        CamlButton chooseInstanceButton = CamlButton.outlined(UiText.tr("home.browseInstances"))
                .withGraphic(new CamlIcon(CamlIcon.Glyph.FOLDER));
        chooseInstanceButton.setMinWidth(0);
        chooseInstanceButton.setMaxWidth(Double.MAX_VALUE);
        chooseInstanceButton.setOnAction(event -> onChooseInstance.run());

        CamlButton manageInstancesButton = CamlButton.outlined(UiText.tr("home.manageInstances"))
                .withGraphic(new CamlIcon(CamlIcon.Glyph.GRID));
        manageInstancesButton.setMinWidth(0);
        manageInstancesButton.setMaxWidth(Double.MAX_VALUE);
        manageInstancesButton.setOnAction(event -> onManageInstances.run());

        GridPane instanceActions = new GridPane();
        instanceActions.getStyleClass().add("app-instance-actions");
        instanceActions.setAlignment(Pos.CENTER_LEFT);
        instanceActions.setMaxWidth(Double.MAX_VALUE);
        ColumnConstraints leftColumn = new ColumnConstraints();
        leftColumn.setPercentWidth(50);
        ColumnConstraints rightColumn = new ColumnConstraints();
        rightColumn.setPercentWidth(50);
        instanceActions.getColumnConstraints().addAll(leftColumn, rightColumn);
        instanceActions.add(chooseInstanceButton, 0, 0);
        instanceActions.add(manageInstancesButton, 1, 0);
        GridPane.setHgrow(chooseInstanceButton, Priority.ALWAYS);
        GridPane.setHgrow(manageInstancesButton, Priority.ALWAYS);

        VBox actions = new VBox(instanceActions, statusLabel, launchBtn);
        actions.getStyleClass().add("app-actions");

        ScrollPane fieldScroll = new ScrollPane(fields);
        fieldScroll.setFitToWidth(true);
        fieldScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        fieldScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        fieldScroll.getStyleClass().add("app-field-scroll");

        setCenter(fieldScroll);
        setBottom(actions);
    }

    private void wireController() {
        controller.setNewestVersionFirst(MinecraftVersionComparator.NEWEST_FIRST);
        controller.setOnSessionsChanged(this::syncSessionState);
        controller.setOnLaunchFailed(this::handleLaunchFailure);
        controller.setOnLaunchStarted(() -> {
            if (!disposed) {
                onLaunchStarted.run();
            }
        });
        controller.setOnXrandrWarning(() -> {
            if (!disposed) {
                showXrandrWarning();
            }
        });
        subscriptions.listen(controller.launchPhaseProperty(), newValue -> {
            if (!disposed) {
                setLaunchState(toUiState(newValue));
            }
        });
        subscriptions.listen(controller.currentStatusProperty(), newValue -> {
            if (!disposed) {
                applyStatus(newValue);
            }
        });
        subscriptions.listen(controller.javaWarningProperty(), newValue -> {
            if (!disposed && newValue != null) {
                showJavaWarning(newValue);
            }
        });
        subscriptions.listen(controller.gameDirectoryInfoProperty(), newValue ->
                updateInstanceInfo());

        subscriptions.listen(launchSettings.selectedVersionProperty(), newValue -> {
            updateInstanceInfo();
            syncSessionState();
        });
        subscriptions.listen(launchSettings.fullVersionIsolationProperty(), newValue ->
                updateInstanceInfo());
        subscriptions.listen(launchSettings.gameDirectoryProperty(), newValue ->
                syncSessionState());
        subscriptions.listen(launchSettings.selectedAccountChoiceProperty(), newValue -> {
            if (newValue != null && !newValue.equals(accountBox.getValue())) {
                accountBox.setValue(newValue);
            }
        });
        subscriptions.listen(accountBox.valueProperty(), newValue -> {
            if (newValue != null) {
                launchSettings.setSelectedAccountChoice(newValue);
            }
            applyAccountMode();
        });

        launchBtn.setOnAction(event -> controller.launchGame(usernameField.getText()));
        controller.attachLaunchSettings(launchSettings);
        HomeViewModel.JavaWarning warning = controller.javaWarningProperty().get();
        if (warning != null) {
            showJavaWarning(warning);
        }
    }

    private void initializeDefaults() {
        updateInstanceInfo();
        refreshGameDirectory(launchSettings.gameDirectory());
        syncSessionState();
    }

    public void refreshGameDirectory(Path gameDirectory) {
        if (gameDirectory == null) {
            updateInstanceInfo();
            return;
        }
        controller.inspectHomeDirectory(gameDirectory, info -> {
            if (!disposed) {
                updateInstanceInfo();
            }
        }, message -> {
            if (!disposed) {
                showStatus(UiText.tr("home.error.inspectDirectory", message), true);
            }
        });
    }

    private void syncSessionState() {
        if (disposed) {
            return;
        }
        controller.syncSessionState();
    }

    private void applyStatus(HomeViewModel.SessionStatus status) {
        if (status == null) {
            hideStatus();
        } else {
            showStatus(status.message(), status.error());
        }
    }

    private static LaunchUiState toUiState(HomeViewModel.HomeLaunchPhase phase) {
        if (phase == HomeViewModel.HomeLaunchPhase.RUNNING) {
            return LaunchUiState.RUNNING;
        }
        if (phase == HomeViewModel.HomeLaunchPhase.PREPARING) {
            return LaunchUiState.PREPARING;
        }
        return LaunchUiState.IDLE;
    }

    private void handleLaunchFailure(HomeViewModel.LaunchFailureNotice notice) {
        if (disposed || !isCurrentInstance(notice.instanceId(), notice.gameDirectory())
                || controller.sessionFor(notice.instanceId(), notice.gameDirectory())
                .filter(session -> !session.sessionId().equals(notice.sessionId()))
                .isPresent()) {
            return;
        }
        showStatus(notice.message(), true);
        showLaunchError(notice.message());
    }

    private boolean isCurrentInstance(String instanceId, Path gameDirectory) {
        Path currentDirectory = launchSettings.gameDirectory();
        return Objects.equals(instanceId, launchSettings.selectedVersion())
                && currentDirectory != null
                && gameDirectory != null
                && currentDirectory.toAbsolutePath().normalize()
                .equals(gameDirectory.toAbsolutePath().normalize());
    }

    private void setLaunchState(LaunchUiState state) {
        launchBtn.setDisable(state.disablesLaunch());
        launchBtn.setText(UiText.tr(state.textKey()));
    }

    private void hideStatus() {
        statusLabel.setText("");
        statusLabel.setVisible(false);
        statusLabel.setManaged(false);
    }

    private void showLaunchError(String message) {
        if (getScene() == null) {
            return;
        }
        Dialog<ButtonType> dialog = LaunchErrorDialog.create(message);
        dialog.initOwner(getScene().getWindow());
        dialog.showAndWait().ifPresent(result -> {
            if (result.getButtonData() == ButtonBar.ButtonData.OK_DONE) {
                controller.launchGame(usernameField.getText());
            }
        });
    }

    private void showXrandrWarning() {
        if (getScene() == null) {
            return;
        }
        Label title = new Label(UiText.tr("launch.warning.xrandr.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label message = new Label(UiText.tr("launch.warning.xrandr.message"));
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        CamlSelectableText commands = new CamlSelectableText(
                UiText.tr("launch.warning.xrandr.commands"));
        commands.setMaxWidth(Double.MAX_VALUE);
        commands.getStyleClass().add("app-launch-warning-commands");

        CamlButton copy = CamlButton.outlined(UiText.tr("common.copy"));
        copy.setOnAction(event -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(commands.getText());
            Clipboard.getSystemClipboard().setContent(content);
            copy.setText(UiText.tr("common.copied"));
        });
        CamlButton close = CamlButton.filled(UiText.tr("common.close"));
        HBox actions = new HBox(copy, close);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");
        close.setOnAction(event -> hideOverlay.run());

        VBox dialog = new VBox(title, message, commands, actions);
        dialog.getStyleClass().add("app-launch-warning-dialog");
        dialog.setMaxHeight(Region.USE_PREF_SIZE);
        showOverlay.accept(dialog);
        Platform.runLater(close::requestFocus);
    }

    private void showJavaWarning(HomeViewModel.JavaWarning warning) {
        if (warning.sessionId().equals(shownJavaWarningSessionId)) {
            return;
        }
        shownJavaWarningSessionId = warning.sessionId();
        JavaCompatibilityCheck check = warning.check();
        Label title = new Label(UiText.tr("launch.warning.java.title"));
        title.getStyleClass().add("app-launch-warning-title");

        Label message = new Label(UiText.tr("launch.warning.java.message",
                check.requiredMajorVersion(), check.selectedMajorVersion()));
        message.getStyleClass().addAll("caml-body-large", "caml-on-surface");
        message.setWrapText(true);

        String adviceText = check.advice().stream()
                .map(advice -> UiText.tr(advice.code(), advice.args().toArray()))
                .collect(java.util.stream.Collectors.joining("\n"));
        CamlSelectableText advice = new CamlSelectableText(adviceText);
        advice.setMaxWidth(Double.MAX_VALUE);
        advice.getStyleClass().add("app-launch-warning-commands");

        CamlButton stop = CamlButton.outlined(UiText.tr("launch.warning.java.stop"));
        stop.setOnAction(event -> {
            hideOverlay.run();
            shownJavaWarningSessionId = null;
            controller.cancelJavaWarning();
        });
        CamlButton force = CamlButton.filled(UiText.tr("launch.warning.java.force"));
        force.setOnAction(event -> {
            hideOverlay.run();
            shownJavaWarningSessionId = null;
            controller.forceJavaLaunch(usernameField.getText());
        });
        HBox actions = new HBox(stop, force);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getStyleClass().add("app-launch-warning-actions");

        VBox dialog = new VBox(title, message, advice, actions);
        dialog.getStyleClass().addAll("app-launch-warning-dialog", "app-overlay-blocking");
        dialog.setMaxHeight(Region.USE_PREF_SIZE);
        showOverlay.accept(dialog);
        Platform.runLater(stop::requestFocus);
    }

    private void updateInstanceInfo() {
        if (disposed) {
            return;
        }
        String version = launchSettings.selectedVersion();
        instanceLabel.setText(version == null || version.isBlank()
                ? UiText.tr("home.instance.current.none")
                : UiText.tr("home.instance.current", version));
        Path gameDirectory = launchSettings.gameDirectory();
        if (gameDirectory == null) {
            gameLocationLabel.setText(UiText.tr("home.gameDirectory.none"));
            styleDetail(gameLocationLabel, true);
            saveLocationLabel.setText(UiText.tr("home.saveLocation.none"));
            styleDetail(saveLocationLabel, true);
            return;
        }

        GameDirectoryInfo info = controller.gameDirectoryInfoProperty().get();
        boolean missing = info != null && !info.directoryExists();
        gameLocationLabel.setText(missing
                ? UiText.tr("home.gameDirectory.missing", gameDirectory)
                : UiText.tr("home.gameDirectory.value", gameDirectory));
        styleDetail(gameLocationLabel, missing);

        if (missing) {
            saveLocationLabel.setText(UiText.tr("home.saveLocation.fixDirectory"));
            styleDetail(saveLocationLabel, true);
            return;
        }
        if (version == null || version.isBlank()) {
            saveLocationLabel.setText(UiText.tr("home.saveLocation.selectInstance"));
            styleDetail(saveLocationLabel, false);
            return;
        }

        boolean isolated = launchSettings.fullVersionIsolation();
        Path savePath = isolated
                ? gameDirectory.resolve("versions").resolve(version).resolve("saves")
                : gameDirectory.resolve("saves");
        String suffix = isolated ? UiText.tr("home.saveLocation.isolated") : "";
        saveLocationLabel.setText(UiText.tr("home.saveLocation.value", savePath) + suffix);
        styleDetail(saveLocationLabel, false);
    }

    private void showStatus(String status, boolean error) {
        statusLabel.setText(status);
        statusLabel.setVisible(true);
        statusLabel.setManaged(true);
        statusLabel.getStyleClass().removeAll("status-ready", "status-error");
        statusLabel.getStyleClass().add(error ? "status-error" : "status-ready");
    }

    private void styleDetail(Label label, boolean error) {
        label.getStyleClass().removeAll("app-instance-info-detail", "app-instance-info-error");
        label.getStyleClass().add(error ? "app-instance-info-error" : "app-instance-info-detail");
    }

    /**
     * 用户名输入框只在“离线用户名”模式下出现。
     *
     * <p>选择账号（含“跟随默认账号”）时整行隐藏并显示说明，避免用户以为这里
     * 输入的昵称会覆盖账号；这也和启动时的真实行为一致——账号模式下该字段被忽略。</p>
     */
    private void applyAccountMode() {
        if (usernameFieldRow == null) {
            return;
        }
        String choice = launchSettings.selectedAccountChoice();
        boolean offline = choice == null || AccountChoice.OFFLINE.equals(choice);
        usernameFieldRow.setVisible(offline);
        usernameFieldRow.setManaged(offline);
        managedUsernameHint.setVisible(!offline);
        managedUsernameHint.setManaged(!offline);
        if (!offline) {
            managedUsernameHint.setText(UiText.tr("home.username.managed", describeChoice(choice)));
        }
    }

    private String describeChoice(String choice) {
        if (AccountChoice.DEFAULT.equals(choice)) {
            for (AccountSummary account : accounts) {
                if (account.id().equals(defaultAccountId)) {
                    return AccountChoice.label(account);
                }
            }
            return UiText.tr("account.choice.default");
        }
        for (AccountSummary account : accounts) {
            if (account.id().equals(choice)) {
                return AccountChoice.label(account);
            }
        }
        return choice;
    }

    private void refreshAccounts() {
        accountController.loadAccounts(loaded -> {
            if (disposed) {
                return;
            }
            this.accounts = loaded == null ? List.of() : loaded;
            rebuildAccountChoices();
            loadDefaultAccount();
        }, error -> {
            if (disposed) {
                return;
            }
            showStatus(UiText.tr("home.error.loadAccounts", error), true);
            this.accounts = List.of();
            rebuildAccountChoices();
        });
    }

    /**
     * 重建账号下拉框。
     *
     * <p>已保存的选择对应的账号可能已经在设置页被删除：这时回退到“跟随默认账号”，
     * 否则下拉框会显示空白，用户直到启动时才看到“账号不存在”。回写会经过
     * {@code accountBox} 的监听器同步到 {@code launchSettings}。</p>
     */
    private void rebuildAccountChoices() {
        List<String> items = new ArrayList<>();
        items.add(AccountChoice.DEFAULT);
        items.add(AccountChoice.OFFLINE);
        for (AccountSummary account : accounts) {
            items.add(account.id());
        }
        String saved = launchSettings.selectedAccountChoice();
        accountBox.getItems().setAll(items);
        accountBox.setValue(saved != null && items.contains(saved)
                ? saved
                : AccountChoice.DEFAULT);
        applyAccountMode();
    }

    /**
     * 读取全局默认账号，用于在“跟随默认账号”时显示具体账号名。
     */
    private void loadDefaultAccount() {
        accountController.loadDefaultAccountId(id -> {
            if (disposed) {
                return;
            }
            defaultAccountId = id;
            applyAccountMode();
        }, error -> {
        });
    }

    /**
     * 账号或实例变化后重新加载账号列表（设置页新增账号后回到主页即可见）。
     */
    public void reloadAccounts() {
        refreshAccounts();
    }

    public void dispose() {
        disposed = true;
        subscriptions.close();
        shownJavaWarningSessionId = null;
        controller.deferJavaWarning();
    }
}
