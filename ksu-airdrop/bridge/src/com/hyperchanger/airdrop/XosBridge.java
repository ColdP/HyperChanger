// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2026 btm_m
package com.hyperchanger.airdrop;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Clean-room Binder service implementing com.domestic.xoscomm.IDomesticXOsComm/default.
 * Transaction codes match MiShare 5.4.4 (50404) IDomesticXOsComm.Stub:
 *   1: startDomestXOsComm(IBinder token, int channel)
 *   2: stopDomestXOsComm()
 *   3: getStatus() -> String
 *
 * Uses separate stateLock and shellLock monitors so stopDomestXOsComm() and Binder death
 * callbacks can cancel/supersede an in-flight radio transition without blocking on shell I/O.
 */
public final class XosBridge extends Binder {
    private static final String DESCRIPTOR = "com.domestic.xoscomm.IDomesticXOsComm";
    private static final String SERVICE_NAME = DESCRIPTOR + "/default";
    private static final String DEFAULT_RADIO_SCRIPT = "/data/local/tmp/xos/hc-airdrop/radio.sh";
    private static final int EFFECTIVE_CHANNEL = 149;
    private static final int IDLE_GRACE_SECONDS = 2;
    private static final int SHELL_TIMEOUT_SECONDS = 120;

    private static final ScheduledExecutorService TIMEOUT_POOL =
            Executors.newSingleThreadScheduledExecutor();

    private final int allowedUid;
    private final String radioScript;
    private final Object stateLock = new Object();
    private final Object shellLock = new Object();
    private final ScheduledExecutorService cleanupPool =
            Executors.newSingleThreadScheduledExecutor();

    private IBinder owner;
    private IBinder.DeathRecipient deathRecipient;
    private ScheduledFuture<?> pendingRestore;
    private int generation;
    private boolean active;

    private XosBridge(int allowedUid, String radioScript) {
        this.allowedUid = allowedUid;
        this.radioScript = radioScript;
        attachInterface(null, DESCRIPTOR);
    }

    private static String resolveRadioScript() {
        String override = System.getenv("XOS_RADIO_SCRIPT");
        return (override != null && !override.trim().isEmpty())
                ? override.trim()
                : DEFAULT_RADIO_SCRIPT;
    }

    private void enforceAllowedCaller() {
        int uid = Binder.getCallingUid();
        if (uid != 0 && uid != allowedUid) {
            throw new SecurityException("XosBridge permits only root or MiShare UID " + allowedUid);
        }
    }

    private void runRadio(String action) throws IOException, InterruptedException {
        System.out.println("RADIO_COMMAND=" + action);
        System.out.flush();
        Process process = new ProcessBuilder("/system/bin/sh", radioScript, action)
                .redirectErrorStream(true)
                .start();
        ScheduledFuture<?> killer = TIMEOUT_POOL.schedule(
                process::destroyForcibly,
                SHELL_TIMEOUT_SECONDS,
                TimeUnit.SECONDS);
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                System.out.println(line);
                System.out.flush();
            }
        }
        int exitCode = process.waitFor();
        killer.cancel(false);
        if (exitCode != 0) {
            throw new IOException("radio.sh " + action + " exited with " + exitCode);
        }
    }

    private void startSession(IBinder token, int requestedChannel) throws Exception {
        if (token == null) {
            throw new IllegalArgumentException("Client death token must not be null");
        }
        final int sessionGen;
        synchronized (stateLock) {
            sessionGen = ++generation;
            if (pendingRestore != null) {
                pendingRestore.cancel(false);
                pendingRestore = null;
            }
            if (owner != null && deathRecipient != null) {
                owner.unlinkToDeath(deathRecipient, 0);
                owner = null;
                deathRecipient = null;
            }
            IBinder.DeathRecipient recipient =
                    () -> scheduleRelease(sessionGen, token, "binder-death");
            token.linkToDeath(recipient, 0);
            owner = token;
            deathRecipient = recipient;
        }
        synchronized (shellLock) {
            synchronized (stateLock) {
                if (sessionGen != generation) {
                    return;
                }
            }
            try {
                runRadio("enter");
                synchronized (stateLock) {
                    if (sessionGen == generation) {
                        active = true;
                    }
                }
                System.out.println(
                        "START_OK requested_channel="
                                + requestedChannel
                                + " effective_channel="
                                + EFFECTIVE_CHANNEL
                                + " uid="
                                + allowedUid);
                System.out.flush();
            } catch (Exception error) {
                synchronized (stateLock) {
                    if (sessionGen == generation) {
                        active = false;
                    }
                }
                scheduleRelease(sessionGen, token, "start-failed");
                throw error;
            }
        }
    }

    private void scheduleRelease(Integer expectedGen, IBinder expectedToken, String reason) {
        synchronized (stateLock) {
            if (expectedGen != null && expectedGen.intValue() != generation) {
                return;
            }
            if (expectedToken != null && owner != expectedToken) {
                return;
            }
            final int releaseGen = ++generation;
            if (pendingRestore != null) {
                pendingRestore.cancel(false);
            }
            if (owner != null && deathRecipient != null) {
                owner.unlinkToDeath(deathRecipient, 0);
            }
            owner = null;
            deathRecipient = null;
            int delay = "start-failed".equals(reason) ? 0 : IDLE_GRACE_SECONDS;
            pendingRestore = cleanupPool.schedule(() -> {
                synchronized (stateLock) {
                    if (releaseGen != generation) {
                        return;
                    }
                }
                synchronized (shellLock) {
                    synchronized (stateLock) {
                        if (releaseGen != generation) {
                            return;
                        }
                    }
                    try {
                        runRadio("restore");
                        synchronized (stateLock) {
                            if (releaseGen == generation) {
                                active = false;
                            }
                        }
                        System.out.println("STOP_OK reason=" + reason);
                    } catch (Exception error) {
                        System.out.println("RESTORE_ERROR " + error);
                    } finally {
                        System.out.flush();
                    }
                }
            }, delay, TimeUnit.SECONDS);
        }
    }

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws RemoteException {
        if (code == INTERFACE_TRANSACTION) {
            reply.writeString(DESCRIPTOR);
            return true;
        }
        if (code >= FIRST_CALL_TRANSACTION && code <= LAST_CALL_TRANSACTION) {
            data.enforceInterface(DESCRIPTOR);
            enforceAllowedCaller();
        }
        try {
            switch (code) {
                case 1:
                    startSession(data.readStrongBinder(), data.readInt());
                    reply.writeNoException();
                    return true;
                case 2:
                    scheduleRelease(null, null, "client-stop");
                    reply.writeNoException();
                    return true;
                case 3:
                    final boolean currentActive;
                    synchronized (stateLock) {
                        currentActive = active;
                    }
                    reply.writeNoException();
                    reply.writeString(
                            "{\"bridge\":\"hyperchanger-airdrop\",\"active\":"
                                    + currentActive
                                    + ",\"effectiveChannel\":"
                                    + EFFECTIVE_CHANNEL
                                    + "}");
                    return true;
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: XosBridge <mishare-uid>");
            System.exit(2);
        }
        int uid = Integer.parseInt(args[0]);
        XosBridge bridge = new XosBridge(uid, resolveRadioScript());
        Class.forName("android.os.ServiceManager")
                .getMethod("addService", String.class, IBinder.class)
                .invoke(null, SERVICE_NAME, bridge);
        System.out.println(
                "XOS_BRIDGE_READY allowed_uid=" + bridge.allowedUid + " radio=" + bridge.radioScript);
        System.out.flush();
        new CountDownLatch(1).await();
    }
}
