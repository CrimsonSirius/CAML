package org.chs.camlauncher.front.viewmodel;

import javafx.beans.property.*;
import org.chs.camlauncher.backend.runtime.model.JavaSelectionMode;
import org.chs.camlauncher.front.text.AccountChoice;

import java.nio.file.Path;

/**
 * 主页和设置页共享的启动参数。
 */
public class LaunchSettings {
    private final ObjectProperty<Path> gameDirectory = new SimpleObjectProperty<>(this, "gameDirectory");
    private final StringProperty selectedInstanceId =
            new SimpleStringProperty(this, "selectedInstanceId");
    private final BooleanProperty fullVersionIsolation =
            new SimpleBooleanProperty(this, "fullVersionIsolation");
    private final ObjectProperty<JavaSelectionMode> javaSelectionMode =
            new SimpleObjectProperty<>(this, "javaSelectionMode");
    private final ObjectProperty<Path> selectedJavaPath =
            new SimpleObjectProperty<>(this, "selectedJavaPath");
    private final BooleanProperty autoGameLanguage =
            new SimpleBooleanProperty(this, "autoGameLanguage");
    private final StringProperty selectedAccountChoice =
            new SimpleStringProperty(this, "selectedAccountChoice", AccountChoice.DEFAULT);
    private final StringProperty offlineUsername =
            new SimpleStringProperty(this, "offlineUsername", "player");
    private final StringProperty jvmArguments = new SimpleStringProperty(this, "jvmArguments", "");
    private final IntegerProperty maxMemoryMb =
            new SimpleIntegerProperty(this, "maxMemoryMb", 4096);

    public LaunchSettings(int maxMemoryMb, Path gameDirectory, boolean fullVersionIsolation,
                          String selectedInstanceId, JavaSelectionMode javaSelectionMode,
                          Path selectedJavaPath, boolean autoGameLanguage, String jvmArguments) {
        this.maxMemoryMb.set(maxMemoryMb);
        this.gameDirectory.set(gameDirectory);
        this.fullVersionIsolation.set(fullVersionIsolation);
        this.javaSelectionMode.set(javaSelectionMode == null
                ? JavaSelectionMode.AUTO
                : javaSelectionMode);
        this.selectedJavaPath.set(selectedJavaPath);
        this.autoGameLanguage.set(autoGameLanguage);
        this.jvmArguments.set(jvmArguments == null ? "" : jvmArguments);
        this.selectedInstanceId.set(selectedInstanceId == null || selectedInstanceId.isBlank()
                ? "1.21.4"
                : selectedInstanceId);
    }

    public int maxMemoryMb() {
        return maxMemoryMb.get();
    }

    public void setMaxMemoryMb(int maxMemoryMb) {
        this.maxMemoryMb.set(maxMemoryMb);
    }

    public IntegerProperty maxMemoryMbProperty() {
        return maxMemoryMb;
    }

    public Path gameDirectory() {
        return gameDirectory.get();
    }

    public void setGameDirectory(Path gameDirectory) {
        this.gameDirectory.set(gameDirectory);
    }

    public ObjectProperty<Path> gameDirectoryProperty() {
        return gameDirectory;
    }

    public String selectedInstanceId() {
        return selectedInstanceId.get();
    }

    public void setSelectedInstanceId(String selectedInstanceId) {
        this.selectedInstanceId.set(selectedInstanceId);
    }

    public StringProperty selectedInstanceIdProperty() {
        return selectedInstanceId;
    }

    public boolean fullVersionIsolation() {
        return fullVersionIsolation.get();
    }

    public void setFullVersionIsolation(boolean fullVersionIsolation) {
        this.fullVersionIsolation.set(fullVersionIsolation);
    }

    public BooleanProperty fullVersionIsolationProperty() {
        return fullVersionIsolation;
    }

    public JavaSelectionMode javaSelectionMode() {
        return javaSelectionMode.get();
    }

    public void setJavaSelectionMode(JavaSelectionMode mode) {
        javaSelectionMode.set(mode == null ? JavaSelectionMode.AUTO : mode);
    }

    public ObjectProperty<JavaSelectionMode> javaSelectionModeProperty() {
        return javaSelectionMode;
    }

    public Path selectedJavaPath() {
        return selectedJavaPath.get();
    }

    public void setSelectedJavaPath(Path path) {
        selectedJavaPath.set(path);
    }

    public ObjectProperty<Path> selectedJavaPathProperty() {
        return selectedJavaPath;
    }

    public boolean autoGameLanguage() {
        return autoGameLanguage.get();
    }

    public void setAutoGameLanguage(boolean enabled) {
        autoGameLanguage.set(enabled);
    }

    public BooleanProperty autoGameLanguageProperty() {
        return autoGameLanguage;
    }

    public String jvmArguments() {
        return jvmArguments.get();
    }

    public void setJvmArguments(String arguments) {
        jvmArguments.set(arguments == null ? "" : arguments);
    }

    public StringProperty jvmArgumentsProperty() {
        return jvmArguments;
    }

    public String selectedAccountChoice() {
        return selectedAccountChoice.get();
    }

    public void setSelectedAccountChoice(String selectedAccountChoice) {
        this.selectedAccountChoice.set(selectedAccountChoice);
    }

    public StringProperty selectedAccountChoiceProperty() {
        return selectedAccountChoice;
    }

    public String offlineUsername() {
        return offlineUsername.get();
    }

    public void setOfflineUsername(String username) {
        offlineUsername.set(username == null ? "" : username);
    }

    public StringProperty offlineUsernameProperty() {
        return offlineUsername;
    }

    public LaunchSettings copy() {
        LaunchSettings copy = new LaunchSettings(
                maxMemoryMb(),
                gameDirectory(),
                fullVersionIsolation(),
                selectedInstanceId(),
                javaSelectionMode(),
                selectedJavaPath(),
                autoGameLanguage(),
                jvmArguments()
        );
        copy.setSelectedAccountChoice(selectedAccountChoice());
        copy.setOfflineUsername(offlineUsername());
        return copy;
    }
}
