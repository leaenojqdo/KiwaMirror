package org.server.scrcpy;

import org.server.scrcpy.util.Workarounds;

import java.io.IOException;
import java.net.BindException;
import java.net.SocketTimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Server {

    private static String ip = null;
    private static final AtomicBoolean stopRequested = new AtomicBoolean(false);

    public static void requestShutdown() {
        stopRequested.set(true);
    }

    private Server() {
        // not instantiable
    }

    private static void scrcpy(Options options) throws IOException {
        Workarounds.apply();  // init content

        ip = options.getIp();
        stopRequested.set(false);
        final Device device = new Device(options);

        // Keep the shell-side server alive while the client reconnects. The
        // previous implementation accepted exactly one socket and exited as
        // soon as that session was interrupted, making client-side retries useless.
        while (!Thread.currentThread().isInterrupted() && !stopRequested.get()) {
            try (DroidConnection connection = DroidConnection.open(ip)) {
                ScreenEncoder screenEncoder = new ScreenEncoder(options);
                startEventController(device, connection, screenEncoder);

                try {
                    screenEncoder.streamScreen(options, device, connection.getOutputStream());
                } catch (IOException e) {
                    Ln.e("Screen session ended; waiting for client reconnect", e);
                }
            } catch (IOException e) {
                if (e instanceof BindException) {
                    Ln.w("Another scrcpy server session already owns port 7007; this instance will exit");
                    break;
                }
                if (e instanceof SocketTimeoutException) {
                    Ln.i("No client reconnected before the idle timeout; scrcpy server is shutting down");
                    break;
                }
                Ln.e("Unable to establish scrcpy client session; retrying", e);
                try {
                    Thread.sleep(250);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private static void startEventController(final Device device, final DroidConnection connection, ScreenEncoder screenEncoder) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    new EventController(device, connection, screenEncoder).control();
                } catch (IOException e) {
                    // this is expected on close
                    Ln.d("Event controller stopped");
                }
            }
        }).start();
    }

    @SuppressWarnings("checkstyle:MagicNumber")
    private static Options createOptions(String... args) {
//        Options options = new Options();
//
//        if (args.length < 1) {
//            return options;
//        }
//        ip = String.valueOf(args[0]);
//
//
//        if (args.length < 2) {
//            return options;
//        }
//        int maxSize = Integer.parseInt(args[1]) & ~7; // multiple of 8
//        options.setMaxSize(maxSize);
//
//        if (args.length < 3) {
//            return options;
//        }
//        int bitRate = Integer.parseInt(args[2]);
//        options.setBitRate(bitRate);
//
//        if (args.length < 4) {
//            return options;
//        }
//        // use "adb forward" instead of "adb tunnel"? (so the server must listen)
//        boolean tunnelForward = Boolean.parseBoolean(args[3]);
//        options.setTunnelForward(tunnelForward);
//        return options;

        return Options.createOptions(args);
    }

    public static void main(String... args) throws Exception {
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                Ln.e("Exception on thread " + t, e);
            }
        });

        try {
            Process cmd = Runtime.getRuntime().exec("rm /data/local/tmp/scrcpy-server.jar");
            cmd.waitFor();
        } catch (IOException e1) {
            e1.printStackTrace();
        } catch (InterruptedException e1) {
            e1.printStackTrace();
        }

        Options options = createOptions(args);
        scrcpy(options);
    }
}

