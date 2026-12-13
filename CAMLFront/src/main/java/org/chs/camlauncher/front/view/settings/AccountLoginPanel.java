package org.chs.camlauncher.front.view.settings;

import javafx.beans.value.ChangeListener;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.auth.AccountSummary;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlComboBox;
import org.chs.camlauncher.ui.control.CamlPasswordField;
import org.chs.camlauncher.ui.control.CamlTextField;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * 账号设置页的第三方认证服务器登录。
 */
final class AccountLoginPanel extends VBox {
    private final AccountViewModel viewModel;
    private final BiConsumer<String, Boolean> onStatus;
    private final Runnable onLoginSucceeded;
    private final AccountPanelSupport support = new AccountPanelSupport();
    private final CamlComboBox<String> serverBox = new CamlComboBox<>();
    private final CamlTextField customServerField = new CamlTextField();
    private final CamlTextField usernameField = new CamlTextField();
    private final CamlPasswordField passwordField = new CamlPasswordField();
    private final CheckBox rememberBox = new CheckBox(UiText.tr("account.login.remember"));
    private final CamlButton loginButton = CamlButton.filled(UiText.tr("account.login.submit"));
    private Map<String, String> presetNames = Map.of();

    private final ChangeListener<Boolean> yggdrasilRunningListener =
            (observable, oldValue, running) -> loginButton.setDisable(running);

    AccountLoginPanel(AccountViewModel viewModel, BiConsumer<String, Boolean> onStatus,
                      Runnable onLoginSucceeded) {
        this.viewModel = viewModel;
        this.onStatus = onStatus;
        this.onLoginSucceeded = onLoginSucceeded;
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-group");

        Label heading = new Label(UiText.tr("settings.account.login.title"));
        heading.getStyleClass().add("app-settings-group-title");

        Label description = new Label(UiText.tr("settings.account.login.description"));
        description.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        description.setWrapText(true);

        serverBox.setMaxWidth(Double.MAX_VALUE);
        serverBox.setConverter(new javafx.util.StringConverter<>() {
            @Override
            public String toString(String value) {
                return value == null ? "" : serverDisplayName(value);
            }

            @Override
            public String fromString(String value) {
                return serverBox.getItems().stream()
                        .filter(item -> serverDisplayName(item).equals(value))
                        .findFirst()
                        .orElse(null);
            }
        });
        serverBox.valueProperty().addListener((observable, oldValue, value) ->
                customServerField.setDisable(!AccountViewModel.CUSTOM_SERVER_ROOT.equals(value)));

        customServerField.setPromptText(UiText.tr("account.login.customServerPlaceholder"));
        customServerField.setDisable(true);

        usernameField.setMaxWidth(Double.MAX_VALUE);
        passwordField.setMaxWidth(Double.MAX_VALUE);
        rememberBox.setSelected(true);

        loginButton.setMaxWidth(Double.MAX_VALUE);
        loginButton.setOnAction(event -> login());

        Label hint = ViewSupport.hintLabel();
        hint.setText(UiText.tr("account.login.hint"));

        VBox mode = new VBox(
                ViewSupport.buildField(UiText.tr("account.login.server"), serverBox, null),
                ViewSupport.buildField(UiText.tr("account.login.customServer"), customServerField, null),
                ViewSupport.buildField(UiText.tr("account.login.username"), usernameField, null),
                ViewSupport.buildField(UiText.tr("account.login.password"), passwordField, hint),
                rememberBox
        );
        mode.getStyleClass().add("app-fields");

        getChildren().addAll(heading, description, mode, loginButton);
        viewModel.yggdrasilLoginRunningProperty().addListener(yggdrasilRunningListener);
        loginButton.setDisable(viewModel.yggdrasilLoginRunningProperty().get());
    }

    /**
     * 重新登录：把认证服务器与用户名填回登录表单，只留密码给用户输入。
     *
     * <p>不自动发起请求：密码必须由用户重新输入，启动器从不保存密码。</p>
     */
    void prepareRelogin(AccountSummary account) {
        if (account.apiRoot().isBlank()) {
            return;
        }
        List<String> presets = viewModel.presetApiRoots();
        if (AccountViewModel.isPresetApiRoot(account.apiRoot(), presets)) {
            serverBox.setValue(account.apiRoot());
        } else {
            serverBox.setValue(AccountViewModel.CUSTOM_SERVER_ROOT);
            customServerField.setText(account.apiRoot());
        }
        usernameField.setText(account.displayName());
        passwordField.clear();
        passwordField.requestFocus();
        showStatus(UiText.tr("account.login.reloginHint", account.displayName()), false);
    }

    void rebuildServerChoices() {
        presetNames = viewModel.presetServerNames();
        List<String> items = new ArrayList<>(viewModel.presetApiRoots());
        items.add(AccountViewModel.CUSTOM_SERVER_ROOT);
        String previous = serverBox.getValue();
        serverBox.getItems().setAll(items);
        if (previous != null && items.contains(previous)) {
            serverBox.setValue(previous);
        } else {
            serverBox.setValue(items.get(0));
        }
    }

    void dispose() {
        if (support.disposed()) {
            return;
        }
        support.dispose();
        viewModel.yggdrasilLoginRunningProperty().removeListener(yggdrasilRunningListener);
    }

    /**
     * 预设服务器显示名称，取不到时退回地址。
     */
    private String serverDisplayName(String apiRoot) {
        if (AccountViewModel.CUSTOM_SERVER_ROOT.equals(apiRoot)) {
            return UiText.tr("account.login.customServerOption");
        }
        String name = presetNames.get(apiRoot);
        return name == null || name.isBlank() ? apiRoot : name;
    }

    private void login() {
        AccountViewModel.LoginInput input = AccountViewModel.validateLogin(
                serverBox.getValue(), customServerField.getText(),
                usernameField.getText(), passwordField.getText());
        if (input.errorKey() != null) {
            showStatus(UiText.tr(input.errorKey()), true);
            return;
        }

        showStatus(UiText.tr("account.login.running"), false);
        support.track(viewModel.loginYggdrasil(input.apiRoot(), input.username(), input.password(),
                rememberBox.isSelected(),
                support.live(account -> {
                    passwordField.clear();
                    showStatus(UiText.tr("account.login.success",
                            AccountChoice.label(account)), false);
                    onLoginSucceeded.run();
                }),
                support.live(message -> {
                    passwordField.clear();
                    showStatus(message, true);
                })));
    }

    private void showStatus(String message, boolean error) {
        onStatus.accept(message, error);
    }
}
