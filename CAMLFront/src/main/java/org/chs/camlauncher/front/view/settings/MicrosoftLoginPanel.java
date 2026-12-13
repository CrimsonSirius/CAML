package org.chs.camlauncher.front.view.settings;

import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.auth.microsoft.MicrosoftDeviceCode;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.ui.control.CamlButton;

/**
 * 账号设置页的微软设备码登录。
 */
final class MicrosoftLoginPanel extends VBox {
    private final AccountViewModel viewModel;
    private final Runnable onLoginSucceeded;
    private final AccountPanelSupport support = new AccountPanelSupport();
    private final Label microsoftStatus = ViewSupport.hintLabel();
    private final Label microsoftCode = ViewSupport.hintLabel();
    private final Label microsoftUrl = ViewSupport.hintLabel();
    private final CamlButton microsoftLoginButton = CamlButton.filled(
            UiText.tr("account.microsoft.login"));
    private final CamlButton microsoftCopyButton = CamlButton.outlined(
            UiText.tr("account.microsoft.copyCode"));
    private final CamlButton microsoftCopyUrlButton = CamlButton.outlined(
            UiText.tr("account.microsoft.copyUrl"));
    private String microsoftUserCode = "";
    private String microsoftVerificationUri = "";

    private final ChangeListener<MicrosoftDeviceCode> deviceCodeListener =
            (observable, oldValue, newValue) -> {
                if (newValue == null) {
                    clearMicrosoftDeviceCode();
                } else {
                    showMicrosoftDeviceCode(newValue);
                }
            };
    private final ChangeListener<Boolean> microsoftRunningListener =
            (observable, oldValue, running) -> updateMicrosoftControls(running);

    MicrosoftLoginPanel(AccountViewModel viewModel, Runnable onLoginSucceeded) {
        this.viewModel = viewModel;
        this.onLoginSucceeded = onLoginSucceeded;
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-group");

        Label heading = new Label(UiText.tr("settings.account.microsoft.title"));
        heading.getStyleClass().add("app-settings-group-title");

        Label description = new Label(UiText.tr("settings.account.microsoft.description"));
        description.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        description.setWrapText(true);

        microsoftCode.setWrapText(true);
        microsoftUrl.setWrapText(true);
        microsoftCode.setVisible(false);
        microsoftCode.setManaged(false);
        microsoftUrl.setVisible(false);
        microsoftUrl.setManaged(false);

        microsoftCopyButton.setOnAction(event -> copyMicrosoftCode());
        microsoftCopyButton.setDisable(true);
        microsoftCopyUrlButton.setOnAction(event -> copyMicrosoftVerificationUri());
        microsoftCopyUrlButton.setDisable(true);
        microsoftLoginButton.setMaxWidth(Double.MAX_VALUE);
        microsoftLoginButton.setOnAction(event -> loginMicrosoft());

        HBox actions = new HBox(microsoftCopyButton, microsoftCopyUrlButton);
        actions.getStyleClass().add("app-settings-row");
        actions.setAlignment(Pos.CENTER_LEFT);

        getChildren().addAll(heading, description, microsoftStatus,
                microsoftCode, microsoftUrl, actions, microsoftLoginButton);
        viewModel.microsoftDeviceCodeProperty().addListener(deviceCodeListener);
        viewModel.microsoftLoginRunningProperty().addListener(microsoftRunningListener);
        MicrosoftDeviceCode deviceCode = viewModel.microsoftDeviceCodeProperty().get();
        if (deviceCode != null) {
            showMicrosoftDeviceCode(deviceCode);
        }
        updateMicrosoftControls(viewModel.microsoftLoginRunningProperty().get());
    }

    void dispose() {
        if (support.disposed()) {
            return;
        }
        support.dispose();
        viewModel.microsoftDeviceCodeProperty().removeListener(deviceCodeListener);
        viewModel.microsoftLoginRunningProperty().removeListener(microsoftRunningListener);
    }

    private void loginMicrosoft() {
        clearMicrosoftDeviceCode();
        setMicrosoftStatus(UiText.tr("account.microsoft.running"), false);

        support.track(viewModel.loginMicrosoft(null,
                support.live(account -> {
                    setMicrosoftStatus(UiText.tr("account.login.success",
                            AccountChoice.label(account)), false);
                    onLoginSucceeded.run();
                }),
                support.live(message -> setMicrosoftStatus(message, true))));
    }

    private void showMicrosoftDeviceCode(MicrosoftDeviceCode code) {
        microsoftUserCode = code.userCode();
        microsoftVerificationUri = code.verificationUri();
        copyMicrosoftCode();
        microsoftCode.setText(UiText.tr("account.microsoft.userCode", code.userCode()));
        microsoftUrl.setText(UiText.tr("account.microsoft.verificationUri",
                code.verificationUri()));
        microsoftCode.setVisible(true);
        microsoftCode.setManaged(true);
        microsoftUrl.setVisible(true);
        microsoftUrl.setManaged(true);
        microsoftCopyButton.setDisable(false);
        microsoftCopyUrlButton.setDisable(false);
        setMicrosoftStatus(UiText.tr("account.microsoft.codeReady"), false);
    }

    private void clearMicrosoftDeviceCode() {
        microsoftUserCode = "";
        microsoftVerificationUri = "";
        microsoftCode.setVisible(false);
        microsoftCode.setManaged(false);
        microsoftUrl.setVisible(false);
        microsoftUrl.setManaged(false);
        microsoftCopyButton.setDisable(true);
        microsoftCopyUrlButton.setDisable(true);
    }

    private void updateMicrosoftControls(boolean running) {
        microsoftLoginButton.setDisable(running);
        microsoftCopyButton.setDisable(microsoftUserCode.isBlank());
        microsoftCopyUrlButton.setDisable(microsoftVerificationUri.isBlank());
    }

    private void copyMicrosoftCode() {
        if (microsoftUserCode.isBlank()) {
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(microsoftUserCode);
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void copyMicrosoftVerificationUri() {
        if (microsoftVerificationUri.isBlank()) {
            return;
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(microsoftVerificationUri);
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void setMicrosoftStatus(String message, boolean error) {
        microsoftStatus.setText(message == null ? "" : message);
        microsoftStatus.getStyleClass().removeAll("field-hint", "field-hint-error");
        microsoftStatus.getStyleClass().add(error ? "field-hint-error" : "field-hint");
    }
}
