package com.mirto.launcher;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.SystemUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.io.InputStream;
import java.net.URLDecoder;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class ProcessLauncher {
    private static final Logger LOG = LoggerFactory.getLogger(ProcessLauncher.class);

    /** JVM crash log, written in the launcher log folder; %p = pid of the client. */
    static final String ERROR_FILE_NAME = "hs_err_pid%p.log";
    /** Heap dump on OutOfMemoryError, same folder. */
    static final String HEAP_DUMP_FILE_NAME = "java_pid%p.hprof";
    /** Sub-folder of the data folder that collects client logs and crash files. */
    static final String LOGS_FOLDER = "logs";
    /** How long the exit handler waits for the last client output before closing the log. */
    static final long DRAIN_TIMEOUT_MILLIS = 5_000L;
    
    // Overloaded method for backward compatibility
    public void launch(JavaConfig javaConfig, Credential credential, CodeBase codeBase, boolean isShowConsole) throws Exception {
        launch(javaConfig, credential, codeBase, isShowConsole, null, null);
    }
    
    public void launch(JavaConfig javaConfig, Credential credential, CodeBase codeBase, boolean isShowConsole, String iconPath) throws Exception {
        launch(javaConfig, credential, codeBase, isShowConsole, iconPath, null);
    }
    
    public void launch(JavaConfig javaConfig, Credential credential, CodeBase codeBase, boolean isShowConsole, String iconPath, String connectionName) throws Exception {
        log("ProcessLauncher.launch() started");
        log("Parameters - iconPath: '" + iconPath + "', connectionName: '" + connectionName + "', isShowConsole: " + isShowConsole);
        
        log("Operating System Detection:");
        log("   - IS_OS_MAC: " + SystemUtils.IS_OS_MAC);
        log("   - IS_OS_WINDOWS: " + SystemUtils.IS_OS_WINDOWS);
        log("   - IS_OS_LINUX: " + SystemUtils.IS_OS_LINUX);
        log("   - OS Name: " + System.getProperty("os.name"));
        log("   - OS Version: " + System.getProperty("os.version"));
        
        File logsDir = logsDirectory();
        List<String> command = buildCommand(javaConfig, credential, codeBase, iconPath, connectionName,
                Platform.current(), logsDir);

        log("FINAL COMMAND ANALYSIS:");
        log("Total command parts: " + command.size());
        List<String> maskedCommand = maskCredentials(command, credential);
        for (int i = 0; i < maskedCommand.size(); i++) {
            String part = maskedCommand.get(i);
            if (part.startsWith("-Xdock:") || part.startsWith("-Dapp.") || part.startsWith("-Dapple.awt.") || part.startsWith("-Dcom.apple.")) {
                log("   [" + i + "] " + part + " ← IMPORTANT FOR DOCK/TASKBAR");
            } else {
                log("   [" + i + "] " + part);
            }
        }

        ProcessBuilder targetPb = new ProcessBuilder(command);
        targetPb.redirectErrorStream(true);

        log("Starting process...");
        // Debug: print the command being executed, with credentials masked — they must
        // never reach stdout (shell history, consoles, redirected logs) in clear text.
        LOG.info("Executing command: {}", String.join(" ", maskCredentials(command, credential)));

        long startedAt = System.currentTimeMillis();
        Process consoleProcess = isShowConsole ? startJavaConsole(javaConfig, iconPath, connectionName) : null;

        Process targetProcess = targetPb.start();
        if (!targetProcess.isAlive()) {
            log("Target process failed to start");
            throw new IOException("Target process failed to start");
        }
        String pid = getProcessId(targetProcess);
        log("Target process started successfully with PID: " + pid);
        LOG.info("BridgeLink client started (pid {}, {}), console: {}", pid,
                command.get(0), isShowConsole);

        // The client output is always drained to a file: an unread pipe blocks the
        // client once its buffer is full, and the file is what we need to read a crash.
        ClientLogWriter clientLog = openClientLog(logsDir, connectionName);
        Thread drain = startOutputDrain(targetProcess, consoleProcess, clientLog);
        watchExit(targetProcess, connectionName, pid, clientLog, startedAt, drain);

        log("ProcessLauncher.launch() completed successfully!");
        log("Check the dock/taskbar now to see if the tooltip shows 'BridgeLink Administrator'");
    }

    /** Starts the Swing console window and returns its process. */
    private Process startJavaConsole(JavaConfig javaConfig, String iconPath, String connectionName)
            throws IOException {
        log("Starting with console enabled...");

        // Build console command with same platform-specific icon settings as main process
        List<String> consoleCommand = new ArrayList<>();
        consoleCommand.add(javaConfig.getJavaHomeBuilder());
        consoleCommand.add("-Xmx256m");

        // Add platform-specific icon settings for console process
        if (SystemUtils.IS_OS_MAC && iconPath != null && !iconPath.trim().isEmpty()) {
            log("   - Adding macOS dock icon for console: '" + iconPath + "'");
            consoleCommand.add("-Xdock:icon=" + iconPath);

            String consoleDockName = (connectionName != null && !connectionName.trim().isEmpty())
                ? connectionName + " - Console"
                : "BridgeLink Console";
            consoleCommand.add("-Xdock:name=" + consoleDockName);
            consoleCommand.add("-Dcom.apple.mrj.application.apple.menu.about.name=" + consoleDockName);
            consoleCommand.add("-Dapple.awt.application.name=" + consoleDockName);
            consoleCommand.add("-Djava.awt.headless=false");
        } else if (SystemUtils.IS_OS_WINDOWS && iconPath != null && !iconPath.trim().isEmpty()) {
            log("   - Adding Windows taskbar icon for console: '" + iconPath + "'");
            String windowsIconPath = iconPath.replace('/', '\\');
            consoleCommand.add("-Dbridgelink.icon.path=" + windowsIconPath);
        } else if (SystemUtils.IS_OS_LINUX && iconPath != null && !iconPath.trim().isEmpty()) {
            log("   - Adding Linux taskbar icon for console: '" + iconPath + "'");
            consoleCommand.add("-Dapp.icon.path=" + iconPath);

            String consoleAppName = (connectionName != null && !connectionName.trim().isEmpty())
                ? connectionName + " - Console"
                : "BridgeLink Console";
            consoleCommand.add("-Dapp.name=" + consoleAppName);
            consoleCommand.add("-Dapp.tooltip=" + consoleAppName);
            consoleCommand.add("-Djava.awt.headless=false");
        }

        consoleCommand.add("-cp");
        consoleCommand.add(resolveJavaConsoleJar());
        consoleCommand.add("com.mirto.launcher.JavaConsoleDialog");

        ProcessBuilder consolePb = new ProcessBuilder(consoleCommand);
        Process consoleProcess = consolePb.start();
        if (!consoleProcess.isAlive()) {
            log("Console process failed to start");
            throw new IOException("Console process failed to start");
        }
        log("Console process started successfully");
        return consoleProcess;
    }

    /**
     * Reads the client output until the stream ends and copies it to the log file
     * and, when open, to the console window. The thread keeps reading even when the
     * console is gone, so the client can never block on a full pipe.
     */
    private Thread startOutputDrain(Process targetProcess, Process consoleProcess, ClientLogWriter clientLog) {
        Thread pipeThread = new Thread(() -> {
            OutputStream consoleInput = null;
            if (consoleProcess != null) {
                try {
                    consoleInput = consoleProcess.getOutputStream();
                } catch (Exception e) {
                    log("Console input not available: " + e.getMessage());
                }
            }
            // The console error is reported once, but the stream is kept: the user can
            // close the window and the copy to the log file must go on. The file itself
            // is closed by finishClientLog(), after this thread has written the last line.
            AtomicBoolean consoleErrorLogged = new AtomicBoolean(false);
            try (InputStream targetOutput = targetProcess.getInputStream()) {
                byte[] buffer = new byte[8192];
                int bytesRead;
                while ((bytesRead = targetOutput.read(buffer)) != -1) {
                    clientLog.write(buffer, 0, bytesRead);
                    consoleInput = forward(consoleInput, buffer, bytesRead, consoleErrorLogged);
                }
                log("Client output stream closed");
            } catch (IOException e) {
                log("Error in pipe thread: " + e.getMessage());
            } finally {
                if (consoleInput != null) {
                    try {
                        consoleInput.flush();
                        consoleInput.close();
                    } catch (IOException e) {
                        log("Cannot close the console input: " + e.getMessage());
                    }
                }
            }
        }, "bridgelink-output-drain");
        pipeThread.setDaemon(true);
        pipeThread.start();
        return pipeThread;
    }

    /**
     * Writes one buffer to the console window and always returns the same stream.
     * A failed write (window closed, pipe broken) is reported once and retried on the
     * next buffer instead of switching the console off for the rest of the session.
     */
    static OutputStream forward(OutputStream consoleInput, byte[] buffer, int length,
                                AtomicBoolean errorLogged) {
        if (consoleInput == null) {
            return null;
        }
        try {
            consoleInput.write(buffer, 0, length);
            consoleInput.flush();
        } catch (IOException e) {
            if (errorLogged != null && errorLogged.compareAndSet(false, true)) {
                log("Console window not reachable, output continues in the log file: " + e.getMessage());
            }
        }
        return consoleInput;
    }

    /** Logs the exit code and the session duration of the client when it ends. */
    private void watchExit(Process targetProcess, String connectionName, String pid,
                           ClientLogWriter clientLog, long startedAt, Thread drain) {
        targetProcess.onExit().thenAccept(ended -> {
            int exitCode = ended.exitValue();
            long duration = System.currentTimeMillis() - startedAt;
            String label = StringUtils.isBlank(connectionName) ? "BridgeLink" : connectionName;
            if (exitCode == 0) {
                LOG.info("Client '{}' (pid {}) exited with code 0 after {} ms", label, pid, duration);
            } else {
                LOG.warn("Client '{}' (pid {}) exited with code {} after {} ms. Look for {} in {}",
                        label, pid, exitCode, duration, ERROR_FILE_NAME, clientLog.directory());
            }
            finishClientLog(drain, clientLog, exitCode, duration, DRAIN_TIMEOUT_MILLIS);
        }).exceptionally(error -> {
            LOG.warn("Cannot read the exit status of the client: {}", error.getMessage());
            return null;
        });
    }

    /**
     * Waits for the drain thread to write the last line of the client, then closes the
     * client log with the exit code inside. This is the only place that closes it, so
     * the file gets exactly one header and exactly one footer.
     */
    static void finishClientLog(Thread drain, ClientLogWriter clientLog, int exitCode,
                                long durationMillis, long timeoutMillis) {
        if (drain != null) {
            try {
                drain.join(timeoutMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (drain.isAlive()) {
                LOG.warn("Client output still open after {} ms, closing {} with the exit code anyway",
                        timeoutMillis, clientLog.currentFile());
            }
        }
        clientLog.finish(exitCode, durationMillis);
    }

    /** Opens the client log for this session and reports its path. */
    static ClientLogWriter openClientLog(File logsDir, String connectionName) {
        ClientLogWriter writer = new ClientLogWriter(logsDir, connectionName);
        LOG.info("Client output is saved to {}", writer.currentFile());
        return writer;
    }

    /** Log folder for this user: {@code <data>/logs}, created when missing. */
    static File logsDirectory() {
        return logsDirectory(AppDirs.dataHome());
    }

    static File logsDirectory(File dataHome) {
        File logs = new File(dataHome, LOGS_FOLDER);
        if (!logs.isDirectory() && !logs.mkdirs() && !logs.isDirectory()) {
            LOG.warn("Cannot create the log folder {}", logs);
        }
        return logs;
    }
    
    /**
     * Resolves the Java console helper jar. The legacy relative path
     * ("lib/java-console.jar") only worked when the process current directory
     * matched the application directory; packaged layouts (.deb, AppImage,
     * Windows installer) run from arbitrary working directories, so the path is
     * resolved against the location of the launcher jar itself, with fallbacks
     * for the flat unpacked layout used by the source tree.
     */
    private static String resolveJavaConsoleJar() {
        // 1. Next to the launcher jar (packaged layouts: <app>/lib/<launcher>.jar)
        try {
            String jarPath = ProcessLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI().getPath();
            File launcherJar = new File(URLDecoder.decode(jarPath, "UTF-8"));
            File sibling = new File(launcherJar.getParentFile(), "java-console.jar");
            if (sibling.isFile()) {
                return sibling.getAbsolutePath();
            }
            File libSubdir = new File(launcherJar.getParentFile(), "lib/java-console.jar");
            if (libSubdir.isFile()) {
                return libSubdir.getAbsolutePath();
            }
        } catch (Exception ignored) {
            // fall through to legacy relative path
        }
        // 2. Legacy relative path (source tree / current dir == app dir)
        return "lib/java-console.jar";
    }

    private String getProcessId(Process process) {
        try {
            // Try to get PID using reflection for Java 9+
            java.lang.reflect.Method pidMethod = process.getClass().getMethod("pid");
            return String.valueOf(pidMethod.invoke(process));
        } catch (Exception e) {
            // Fallback for Java 8 and earlier
            String processString = process.toString();
            if (processString.contains("pid=")) {
                return processString.replaceAll(".*pid=(\\d+).*", "$1");
            }
            return "unknown";
        }
    }
    
    /** Thin alias over SLF4J so existing call sites keep working unchanged. */
    private static void log(String message) {
        LOG.debug(message);
    }

    /** Returns a copy of the command with username/password replaced by "***". */
    static List<String> maskCredentials(List<String> command, Credential credential) {
        if (credential == null) {
            return command;
        }
        String user = credential.getUsername();
        String pass = credential.getPassword();
        boolean hasUser = StringUtils.isNotBlank(user);
        boolean hasPass = StringUtils.isNotBlank(pass);
        if (!hasUser && !hasPass) {
            return command;
        }
        List<String> masked = new ArrayList<>(command);
        for (int i = 0; i < masked.size(); i++) {
            String part = masked.get(i);
            if ((hasUser && user.equals(part)) || (hasPass && pass.equals(part))) {
                masked.set(i, "***");
            }
        }
        return masked;
    }
    /**
     * Builds the java command line used to start BridgeLink. Kept separate from
     * {@link #launch} so the platform-specific flags can be asserted without
     * starting a process.
     *
     * @param platform target platform, injected so the macOS/Windows branches are
     *                 testable from any host
     * @return the full command line, never null
     */
    static List<String> buildCommand(JavaConfig javaConfig, Credential credential, CodeBase codeBase,
                                     String iconPath, String connectionName, Platform platform) {
        return buildCommand(javaConfig, credential, codeBase, iconPath, connectionName, platform, logsDirectory());
    }

    /**
     * Same as above, with an explicit folder for the JVM crash log and the heap
     * dump. {@code logsDir} may be null to omit those flags (tests, unsupported
     * layouts).
     */
    static List<String> buildCommand(JavaConfig javaConfig, Credential credential, CodeBase codeBase,
                                     String iconPath, String connectionName, Platform platform, File logsDir) {
        List<String> command = new ArrayList<>();
        command.add(javaConfig.getJavaHomeBuilder());
        command.add(javaConfig.getMaxHeapSizeBuilder());
        if(StringUtils.isNotBlank(javaConfig.getJvmOptions()))
            command.addAll(javaConfig.getJvmOptionsList());

        // Added after the user options on purpose: the last value wins in the JVM, so
        // the crash log cannot be redirected elsewhere by mistake.
        if (logsDir != null) {
            command.add("-XX:ErrorFile=" + new File(logsDir, ERROR_FILE_NAME).getAbsolutePath());
            command.add("-XX:+HeapDumpOnOutOfMemoryError");
            command.add("-XX:HeapDumpPath=" + new File(logsDir, HEAP_DUMP_FILE_NAME).getAbsolutePath());
        }

        log("Building platform-specific commands...");

        if (platform == Platform.MAC) {
            log("Configuring macOS dock settings...");
            // Use dynamic icon path if provided, otherwise fall back to default
            String dockIcon = (iconPath != null && !iconPath.trim().isEmpty()) ? iconPath : "icon.png";
            log("   - Dock icon path: '" + dockIcon + "'");
            command.add("-Xdock:icon=" + dockIcon);
            
            // Set the dock tooltip/hover name - this is what shows when you hover over the dock icon
            String dockName = (connectionName != null && !connectionName.trim().isEmpty()) 
                ? connectionName + " - BridgeLink Administrator" 
                : "BridgeLink Administrator";
            log("   - Setting dock name to: '" + dockName + "'");
            command.add("-Xdock:name=" + dockName);
            
            log("   - macOS dock configuration completed");
            
            if("Java 17".equals(javaConfig.getJavaHome())){
                log("   - Adding Java 17 specific options for macOS");
                command.add("--add-opens=java.desktop/com.apple.eawt=ALL-UNNAMED");
            }
        } else if (platform == Platform.WINDOWS) {
            log("Configuring Windows taskbar settings...");
            // Simple icon path configuration for Windows
            if (iconPath != null && !iconPath.trim().isEmpty()) {
                log("   - Using custom icon: '" + iconPath + "'");
                // Convert the icon path to a Windows-friendly format
                String windowsIconPath = iconPath.replace('/', '\\');
                command.add("-Dbridgelink.icon.path=" + windowsIconPath);
            } else {
                log("   - No custom icon specified");
                command.add("-Dbridgelink.icon.path=");
            }
            
            log("   - Windows configuration completed");
        }

        if("Java 17".equals(javaConfig.getJavaHome())){
            command.add("--add-modules=java.sql.rowset");
            command.add("--add-exports=java.base/com.sun.crypto.provider=ALL-UNNAMED");
            command.add("--add-exports=java.base/sun.security.action=ALL-UNNAMED");
            command.add("--add-exports=java.base/sun.security.provider=ALL-UNNAMED");
            command.add("--add-opens=java.base/java.lang=ALL-UNNAMED");
            command.add("--add-opens=java.base/java.lang.reflect=ALL-UNNAMED");
            command.add("--add-opens=java.base/java.math=ALL-UNNAMED");
            command.add("--add-opens=java.base/java.net=ALL-UNNAMED");
            command.add("--add-opens=java.base/java.security=ALL-UNNAMED");
            command.add("--add-opens=java.base/java.security.cert=ALL-UNNAMED");
            command.add("--add-opens=java.base/java.text=ALL-UNNAMED");
            command.add("--add-opens=java.base/java.util=ALL-UNNAMED");
            command.add("--add-opens=java.base/sun.security.pkcs=ALL-UNNAMED");
            command.add("--add-opens=java.base/sun.security.rsa=ALL-UNNAMED");
            command.add("--add-opens=java.base/sun.security.x509=ALL-UNNAMED");
            command.add("--add-opens=java.desktop/java.awt=ALL-UNNAMED");
            command.add("--add-opens=java.desktop/java.awt.color=ALL-UNNAMED");
            command.add("--add-opens=java.desktop/java.awt.font=ALL-UNNAMED");
            command.add("--add-opens=java.desktop/javax.swing=ALL-UNNAMED");
            command.add("--add-opens=java.xml/com.sun.org.apache.xalan.internal.xsltc.trax=ALL-UNNAMED");
        } else {
            log("   - Java version is not Java 17, skipping module options");
        }

        log("Adding application classpath and main class...");
        log("Classpath contains " + codeBase.getClasspath().size() + " JAR files:");
        for (int i = 0; i < codeBase.getClasspath().size(); i++) {
            String jarPath = codeBase.getClasspath().get(i);
            File jarFile = new File(jarPath);
            log("   [" + (i + 1) + "] " + jarPath + " (exists: " + jarFile.exists() + ", size: " + jarFile.length() + " bytes)");
        }
        command.add("-cp");
        String fullClasspath = String.join(File.pathSeparator, codeBase.getClasspath());
        log("Full classpath: " + fullClasspath);
        command.add(fullClasspath);
        
        // Use the standard main class for all platforms
        command.add(codeBase.getMainClass());
        
        for(String arg : codeBase.getArguments()) {
            command.add(arg);
        }

        if(StringUtils.isNotBlank(credential.getUsername())){
            command.add(credential.getUsername());
        }

        if(StringUtils.isNotBlank(credential.getPassword())){
            command.add(credential.getPassword());
        }
        return command;
    }

    /** Builds the command line for the platform this JVM is running on. */
    static List<String> buildCommand(JavaConfig javaConfig, Credential credential, CodeBase codeBase,
                                     String iconPath, String connectionName) {
        return buildCommand(javaConfig, credential, codeBase, iconPath, connectionName, Platform.current(),
                logsDirectory());
    }

    /** Target platform for the launch flags. */
    enum Platform {
        MAC, WINDOWS, LINUX, OTHER;

        static Platform current() {
            if (SystemUtils.IS_OS_MAC) {
                return MAC;
            }
            if (SystemUtils.IS_OS_WINDOWS) {
                return WINDOWS;
            }
            if (SystemUtils.IS_OS_LINUX) {
                return LINUX;
            }
            return OTHER;
        }
    }

}
