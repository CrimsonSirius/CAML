package org.chs.camlauncher.front.view.settings;

import javafx.beans.value.ChangeListener;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import org.chs.camlauncher.backend.auth.AccountSummary;
import org.chs.camlauncher.front.text.AccountChoice;
import org.chs.camlauncher.front.text.UiText;
import org.chs.camlauncher.front.view.common.ViewSupport;
import org.chs.camlauncher.front.viewmodel.account.AccountViewModel;
import org.chs.camlauncher.ui.control.CamlButton;
import org.chs.camlauncher.ui.control.CamlComboBox;
import org.chs.camlauncher.ui.control.CamlRadioButton;
import org.chs.camlauncher.ui.control.CamlTextField;

import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 账号设置页的账号列表、默认账号与账号操作。
 */
final class AccountListPanel extends VBox {
    private final AccountViewModel viewModel;
    private final BiConsumer<String, Boolean> onStatus;
    private final Consumer<AccountSummary> onRelogin;
    private final Runnable onAccountsChanged;
    private final AccountPanelSupport support = new AccountPanelSupport();
    private final VBox accountList = new VBox();
    private final ToggleGroup defaultGroup = new ToggleGroup();
    private boolean suppressDefaultEvents;

    private final ChangeListener<List<AccountSummary>> accountsListener =
            (observable, oldValue, newValue) -> {
                rebuildAccountRows();
                notifyAccountsChanged();
            };
    private final ChangeListener<String> defaultAccountListener =
            (observable, oldValue, newValue) -> selectDefault(newValue);

    AccountListPanel(AccountViewModel viewModel, Label statusLabel,
                     BiConsumer<String, Boolean> onStatus,
                     Consumer<AccountSummary> onRelogin,
                     Runnable onAccountsChanged) {
        this.viewModel = viewModel;
        this.onStatus = onStatus;
        this.onRelogin = onRelogin;
        this.onAccountsChanged = onAccountsChanged;
        setMaxWidth(Double.MAX_VALUE);
        getStyleClass().add("app-settings-group");

        Label heading = new Label(UiText.tr("settings.account.title"));
        heading.getStyleClass().add("app-settings-group-title");

        Label description = new Label(UiText.tr("settings.account.description"));
        description.getStyleClass().addAll("caml-body-medium", "caml-on-surface-muted");
        description.setWrapText(true);

        accountList.getStyleClass().add("app-settings-block");

        CamlTextField offlineField = new CamlTextField();
        offlineField.setPromptText(UiText.tr("account.offline.placeholder"));
        CamlButton addOffline = CamlButton.outlined(UiText.tr("account.offline.add"));
        addOffline.setOnAction(event -> {
            String name = offlineField.getText() == null ? "" : offlineField.getText().trim();
            String validationError = AccountViewModel.validateOfflineUsername(name);
            if (validationError != null) {
                showStatus(UiText.tr(validationError), true);
                return;
            }
            support.track(viewModel.addOfflineAccount(name, support.live(account -> {
                offlineField.clear();
                showStatus(UiText.tr("account.offline.added", account.displayName()), false);
                refresh();
            }), support.live(message -> showStatus(message, true))));
        });

        HBox offlineRow = new HBox(offlineField, addOffline);
        offlineRow.getStyleClass().add("app-settings-row");
        offlineRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(offlineField, Priority.ALWAYS);

        getChildren().addAll(heading, description, accountList,
                ViewSupport.buildField(UiText.tr("account.offline.label"), offlineRow, null),
                statusLabel);
        viewModel.accountsProperty().addListener(accountsListener);
        viewModel.defaultAccountIdProperty().addListener(defaultAccountListener);
        rebuildAccountRows();
    }

    void refresh() {
        if (support.disposed()) {
            return;
        }
        support.track(viewModel.refreshAccounts(support.live(message -> showStatus(message, true))));
    }

    void dispose() {
        if (support.disposed()) {
            return;
        }
        support.dispose();
        viewModel.accountsProperty().removeListener(accountsListener);
        viewModel.defaultAccountIdProperty().removeListener(defaultAccountListener);
    }

    private static String profileLabel(AccountSummary account, String profileId) {
        if (profileId == null) {
            return "";
        }
        return account.profiles().stream()
                .filter(profile -> profile.sameId(profileId))
                .map(profile -> profile.name().isBlank() ? profile.id() : profile.name())
                .findFirst()
                .orElse(profileId);
    }

    private static String accountMeta(AccountSummary account) {
        String kind = switch (account.type()) {
            case OFFLINE -> UiText.tr("account.choice.offline");
            case YGGDRASIL -> account.serverName().isBlank()
                    ? UiText.tr("settings.account.login.title")
                    : account.serverName();
            case MICROSOFT -> UiText.tr("settings.account.microsoft.title");
        };
        return account.needsLogin()
                ? kind + " · " + UiText.tr("account.list.needsLogin")
                : kind;
    }

    private void rebuildAccountRows() {
        accountList.getChildren().clear();
        List<AccountSummary> accounts = viewModel.cachedAccounts();
        if (accounts.isEmpty()) {
            Label empty = ViewSupport.hintLabel();
            empty.getStyleClass().add("app-empty-state");
            empty.setText(UiText.tr("account.list.empty"));
            accountList.getChildren().add(empty);
            return;
        }

        suppressDefaultEvents = true;
        defaultGroup.getToggles().clear();
        VBox rows = new VBox();
        rows.getStyleClass().add("app-account-list");
        for (AccountSummary account : accounts) {
            Label initial = new Label(account.displayName().isBlank()
                    ? "?"
                    : account.displayName().substring(0, 1).toUpperCase());
            initial.getStyleClass().add("app-account-avatar-text");
            StackPane avatar = new StackPane(initial);
            avatar.getStyleClass().addAll("app-account-avatar", switch (account.type()) {
                case OFFLINE -> "app-account-avatar-offline";
                case YGGDRASIL -> "app-account-avatar-yggdrasil";
                case MICROSOFT -> "app-account-avatar-microsoft";
            });

            CamlRadioButton isDefault = new CamlRadioButton(UiText.tr("account.list.default"));
            isDefault.setToggleGroup(defaultGroup);
            isDefault.setUserData(account.id());
            isDefault.selectedProperty().addListener((observable, oldValue, selected) -> {
                if (selected && !suppressDefaultEvents) {
                    support.track(viewModel.saveDefaultAccount(account.id(),
                            support.live(() -> showStatus(UiText.tr("account.default.saved",
                                    AccountChoice.label(account)), false)),
                            support.live(message -> showStatus(message, true))));
                }
            });

            Label name = new Label(AccountChoice.label(account));
            name.getStyleClass().add("app-account-name");
            Label meta = new Label(accountMeta(account));
            meta.getStyleClass().add("app-account-meta");
            if (account.needsLogin()) {
                meta.getStyleClass().add("app-account-meta-error");
            }
            VBox info = new VBox(name, meta);
            info.getStyleClass().add("app-account-info");

            HBox controls = new HBox(isDefault);
            controls.getStyleClass().add("app-account-controls");
            controls.setAlignment(Pos.CENTER_RIGHT);

            HBox row = new HBox(avatar, info, controls);
            row.getStyleClass().add("app-account-row");
            row.setAlignment(Pos.CENTER_LEFT);
            HBox.setHgrow(info, Priority.ALWAYS);

            if (account.needsLogin()) {
                CamlButton relogin = CamlButton.outlined(UiText.tr("account.list.relogin"));
                relogin.setOnAction(event -> onRelogin.accept(account));
                controls.getChildren().add(relogin);
            }

            if (account.multiProfile()) {
                // 多角色账号：允许在账号内切换角色，切换后账号 id 不变。
                CamlComboBox<String> profileBox = new CamlComboBox<>();
                for (var profile : account.profiles()) {
                    profileBox.getItems().add(profile.id());
                }
                profileBox.setConverter(new javafx.util.StringConverter<>() {
                    @Override
                    public String toString(String value) {
                        return profileLabel(account, value);
                    }

                    @Override
                    public String fromString(String value) {
                        return profileBox.getItems().stream()
                                .filter(item -> profileLabel(account, item).equals(value))
                                .findFirst()
                                .orElse(null);
                    }
                });
                profileBox.setValue(account.uuid());
                profileBox.valueProperty().addListener((observable, oldValue, value) -> {
                    if (value == null || value.equals(oldValue)
                            || value.equalsIgnoreCase(account.uuid())) {
                        return;
                    }
                    profileBox.setDisable(true);
                    support.track(viewModel.switchProfile(account.id(), value, support.live(switched -> {
                        profileBox.setDisable(false);
                        showStatus(UiText.tr("account.profile.switched",
                                AccountChoice.label(switched)), false);
                        refresh();
                    }), support.live(message -> {
                        profileBox.setDisable(false);
                        profileBox.setValue(oldValue);
                        showStatus(message, true);
                    })));
                });

                Label profileLabel = new Label(UiText.tr("account.profile.label"));
                profileLabel.getStyleClass().add("caml-label-small");
                profileBox.getStyleClass().add("app-account-profile");
                controls.getChildren().addAll(profileLabel, profileBox);
            }

            CamlButton remove = CamlButton.outlined(UiText.tr("account.list.remove"));
            remove.getStyleClass().add("app-destructive-action");
            remove.setOnAction(event -> support.track(
                    viewModel.removeAccount(account.id(), support.live(() -> {
                        showStatus(UiText.tr("account.removed",
                                AccountChoice.label(account)), false);
                        refresh();
                    }), support.live(message -> showStatus(message, true)))));
            controls.getChildren().add(remove);

            rows.getChildren().add(row);
        }
        accountList.getChildren().add(rows);
        suppressDefaultEvents = false;

        selectDefault(viewModel.defaultAccountIdProperty().get());
    }

    private void selectDefault(String accountId) {
        suppressDefaultEvents = true;
        defaultGroup.getToggles().stream()
                .filter(toggle -> Objects.equals(toggle.getUserData(), accountId))
                .findFirst()
                .ifPresent(toggle -> toggle.setSelected(true));
        suppressDefaultEvents = false;
    }

    private void notifyAccountsChanged() {
        if (onAccountsChanged != null) {
            onAccountsChanged.run();
        }
    }

    private void showStatus(String message, boolean error) {
        onStatus.accept(message, error);
    }
}
