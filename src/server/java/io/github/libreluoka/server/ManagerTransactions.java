package io.github.libreluoka.server;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Handles manager-only control-plane transactions (handshake, exit, grant management,
 * diagnostics, and package lifecycle forwarding).
 */
final class ManagerTransactions {
    private ManagerTransactions() {}

    static boolean handleManagerHandshake(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        int requestedVersion = data.readInt();
        if (requestedVersion != 1 || data.dataAvail() != 0) {
            throw new IllegalArgumentException("unsupported manager handshake");
        }
        if (reply == null) throw new IllegalArgumentException("handshake requires a reply");
        reply.writeNoException();
        reply.writeString("libreluoka.manager");
        reply.writeInt(1);
        reply.writeInt(1 | 2 | 4 | 8);
        return true;
    }

    static boolean handleExit(Parcel data, Parcel reply, boolean clear) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        if (clear && (data.dataAvail() != 0 || reply == null)) {
            throw new IllegalArgumentException("clearAndStop takes no arguments and requires a reply");
        }
        boolean removed = !clear || DeploymentFiles.remove(new java.io.File("/data/local/tmp"));
        LibreLuokaHybridServer.log("exit: shutting down by manager request");
        if (reply != null) {
            reply.writeNoException();
            if (clear) reply.writeInt(removed ? 1 : 0);
        }
        new Thread(() -> {
            try { Thread.sleep(100); } catch (Exception e) {}
            LibreLuokaHybridServer.cleanupAllRishSessions();
            LibreLuokaHybridServer.sRemoteProcesses.cleanupAll();
            LibreLuokaHybridServer.sUserServices.shutdown();
            LibreLuokaHybridServer.sManagerRequestExecutor.close();
            LibreLuokaHybridServer.sPermissionRequestScheduler.shutdownNow();
            System.exit(0);
        }).start();
        return true;
    }

    static boolean handleIsHidden(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        int uid = data.readInt();
        int userId = uid / 100000;
        int decision = LibreLuokaHybridServer.checkDecisionForUid(userId, uid);
        boolean hidden = (decision == LibreLuokaHybridServer.DECISION_HIDDEN);
        LibreLuokaHybridServer.log("isHidden: uid=" + uid + " user=" + userId + " -> " + hidden);
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(hidden ? 1 : 0);
        }
        return true;
    }

    static boolean handleDispatchPermissionResult(ClassLoader classLoader,
            Parcel data, Parcel reply, int flags) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        int requestUid = data.readInt();
        int requestPid = data.readInt();
        int requestCode = data.readInt();
        int hasBundleFlag = data.readInt();
        if (hasBundleFlag != 0 && hasBundleFlag != 1) {
            throw new IllegalArgumentException("invalid permission result Bundle marker");
        }
        boolean allowed = false;
        boolean onetime = false;
        String requestToken = null;
        if (hasBundleFlag == 1) {
            Bundle resultData = data.readBundle(classLoader);
            if (resultData != null) {
                allowed = resultData.getBoolean(
                        "shizuku:request-permission-reply-allowed", false);
                onetime = resultData.getBoolean(
                        "shizuku:request-permission-reply-is-onetime", false);
                requestToken = resultData.getString("libreluoka:request-token");
                if (resultData.containsKey("libreluoka:request-token")
                        && (requestToken == null || requestToken.isEmpty())) {
                    throw new SecurityException("invalid permission result token");
                }
            }
        }
        AndroidCompat.enforceNoDataAvail(data);
        LibreLuokaHybridServer.log("dispatchPermissionResult: uid=" + requestUid
                + " pid=" + requestPid + " allowed=" + allowed + " onetime=" + onetime);

        // Every code 105 result must resolve a live pending requestPermission
        // that the server issued to the manager. When libreluoka:request-token is
        // supplied in the Bundle, match it for replay protection.
        int userId = requestUid / 100000;
        ClientRegistry.ClientRecord<IBinder> requester =
                LibreLuokaHybridServer.findExactClient(requestUid, requestPid);
        PendingPermissionRequestStore.Entry pending = null;
        if (requester != null) {
            if (requestToken != null && !requestToken.isEmpty()) {
                pending = requester.pendingRequests.take(requestCode, requestToken);
            } else {
                pending = requester.pendingRequests.take(requestCode);
            }
        }
        if (pending == null) {
            throw new SecurityException("permission result has no exact pending requester");
        }
        try {
            if (!(allowed && onetime)) {
                LibreLuokaHybridServer.persistGrantForUidWithIdentity(userId, requestUid,
                        allowed ? LibreLuokaHybridServer.FLAG_ALLOWED
                                : LibreLuokaHybridServer.FLAG_DENIED,
                        allowed ? 0 : System.currentTimeMillis() + GrantRecord.DENIAL_COOLDOWN_MILLIS);
            }
        } catch (RuntimeException error) {
            AttachTransactions.sendDispatchRequestPermissionResult(
                    requester, requestCode, false, false);
            throw error;
        }

        if (allowed && onetime) {
            requester.grantState.allowForSession();
        } else {
            requester.grantState.clearSession();
        }
        int notified = AttachTransactions.sendDispatchRequestPermissionResult(
                requester, requestCode, allowed, onetime) ? 1 : 0;
        LibreLuokaHybridServer.log("dispatchPermissionResult: notified " + notified + " client(s)");

        if (!allowed) {
            LibreLuokaHybridServer.revokeCleanup(userId, requestUid);
        }
        // Only an in-app decision advances the manager's queue locally.
        if (LibreLuokaHybridServer.isShellOrRootUid(Binder.getCallingUid())) {
            pending.withdraw();
        }

        if (reply != null && (flags & IBinder.FLAG_ONEWAY) == 0) {
            reply.writeNoException();
        }
        return true;
    }

    static boolean handleGetFlagsForUid(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        int uid = data.readInt();
        int mask = data.readInt();
        int decision = LibreLuokaHybridServer.checkDecisionForUid(uid / 100000, uid);
        int flagValue = GrantStore.managerWireFlagFromDecision(decision);
        LibreLuokaHybridServer.log("getFlagsForUid: uid=" + uid + " mask=" + mask
                + " -> " + (flagValue & mask));
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(flagValue & mask);
        }
        return true;
    }

    static boolean handleUpdateFlagsForUid(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        int uid = data.readInt();
        int mask = data.readInt();
        int value = data.readInt();
        int validMask = LibreLuokaHybridServer.MANAGER_WIRE_FLAG_ALLOWED
                | LibreLuokaHybridServer.MANAGER_WIRE_FLAG_DENIED
                | LibreLuokaHybridServer.MANAGER_WIRE_FLAG_HIDDEN;
        if (mask == 0 || (mask & ~validMask) != 0 || (value & ~mask) != 0) {
            throw new IllegalArgumentException(
                    "updateFlagsForUid received invalid mask=" + mask + " value=" + value);
        }
        int userId = uid / 100000;
        int currentDecision = LibreLuokaHybridServer.checkDecisionForUid(userId, uid);
        int currentWire = GrantStore.managerWireFlagFromDecision(currentDecision);
        int nextWire = (currentWire & ~mask) | (mask & value);
        if (nextWire == 0) {
            LibreLuokaHybridServer.clearGrantForUidMode(userId, uid);
            LibreLuokaHybridServer.log("updateFlagsForUid: cleared grant uid=" + uid
                    + " mask=" + mask + " value=" + value);
            LibreLuokaHybridServer.revokeCleanup(userId, uid);
            if (reply != null) reply.writeNoException();
            return true;
        }
        int grantFlags = GrantStore.grantFlagsFromManagerWire(nextWire);
        LibreLuokaHybridServer.persistGrantForUidWithIdentity(userId, uid, grantFlags);
        LibreLuokaHybridServer.log("updateFlagsForUid: uid=" + uid + " mask=" + mask
                + " value=" + value + " next=" + nextWire + " -> grantFlags=" + grantFlags);

        boolean allowed = grantFlags == LibreLuokaHybridServer.FLAG_ALLOWED;
        int notified = AttachTransactions.dispatchPermissionResultToClients(
                uid, -1, -1, allowed, false);
        if (notified > 0) {
            LibreLuokaHybridServer.log("updateFlagsForUid: resolved " + notified
                    + " pending client request(s)");
        }

        if (!allowed) {
            LibreLuokaHybridServer.revokeCleanup(userId, uid);
        }

        if (reply != null) reply.writeNoException();
        return true;
    }

    static boolean handleGetDiagnostics(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        if (reply != null) {
            reply.writeNoException();
            reply.writeString(LibreLuokaHybridServer.serverDiagnostics());
        }
        return true;
    }

    static boolean handleGetGrantSnapshots(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        List<String> fields = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int serverMode = LibreLuokaHybridServer.sServerMode;

        // Union (a) installed packages declaring API_V23, (b) persisted grants in
        // sGrantStore for this server mode, and (c) currently attached clients so
        // rish terminal apps (e.g. com.termux) appear in Authorized Applications.
        Map<Integer, Set<String>> candidatesByUser = new LinkedHashMap<>();
        for (Integer userId : LibreLuokaProviderDelivery.getUserIds()) {
            Set<String> packages = candidatesByUser.computeIfAbsent(
                    userId, ignored -> new LinkedHashSet<>());
            packages.addAll(LibreLuokaProviderDelivery.scanApiV23Packages(userId));
        }
        for (GrantRecord record : LibreLuokaHybridServer.sGrantStore.snapshotRecords()) {
            if (record.serverMode != serverMode || record.packageName.isEmpty()) continue;
            candidatesByUser.computeIfAbsent(record.userId, ignored -> new LinkedHashSet<>())
                    .add(record.packageName);
        }
        for (ClientRegistry.ClientRecord<IBinder> client
                : LibreLuokaHybridServer.sClientRegistry.values()) {
            if (client.packageName.isEmpty()) continue;
            candidatesByUser.computeIfAbsent(client.userId, ignored -> new LinkedHashSet<>())
                    .add(client.packageName);
        }

        for (Map.Entry<Integer, Set<String>> entry : candidatesByUser.entrySet()) {
            int userId = entry.getKey();
            for (String packageName : entry.getValue()) {
                if (packageName.isEmpty()
                        || LibreLuokaHybridServer.MANAGER_PACKAGE.equals(packageName)) {
                    continue;
                }
                try {
                    int uid = LibreLuokaHybridServer.sPackageIdentityResolver
                            .getPackageUid(packageName, userId);
                    String digest = LibreLuokaHybridServer.sPackageIdentityResolver
                            .getSigningDigest(packageName, userId);
                    if (uid < 0 || digest.isEmpty()) continue;
                    int decision = LibreLuokaHybridServer.sGrantStore.checkAttachPermission(
                            userId, uid, packageName, digest, serverMode);
                    String identity = packageName + "\u0000" + digest + "\u0000" + uid
                            + "\u0000" + userId + "\u0000" + serverMode;
                    if (!seen.add(identity)) continue;
                    fields.add(packageName);
                    fields.add(digest);
                    fields.add(Integer.toString(uid));
                    fields.add(Integer.toString(userId));
                    fields.add(Integer.toString(serverMode));
                    fields.add(Integer.toString(GrantStore.managerWireFlagFromDecision(decision)));
                } catch (Exception error) {
                    LibreLuokaHybridServer.log("grant snapshot identity failed for " + packageName
                            + " user=" + userId + ": " + error.getMessage());
                }
            }
        }
        if (reply != null) {
            reply.writeNoException();
            reply.writeStringList(fields);
        }
        return true;
    }

    static boolean handleUpdateGrantSnapshot(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        int userId = data.readInt();
        int uid = data.readInt();
        String packageName = data.readString();
        String signingDigest = data.readString();
        int mode = data.readInt();
        int value = data.readInt();
        if (userId < 0 || uid < 0 || uid / 100000 != userId
                || mode != LibreLuokaHybridServer.sServerMode
                || packageName == null || packageName.isEmpty()
                || signingDigest == null || signingDigest.isEmpty()
                || (value != LibreLuokaHybridServer.MANAGER_WIRE_FLAG_ALLOWED
                && value != LibreLuokaHybridServer.MANAGER_WIRE_FLAG_DENIED
                && value != LibreLuokaHybridServer.MANAGER_WIRE_FLAG_HIDDEN)) {
            throw new IllegalArgumentException("invalid exact grant snapshot identity");
        }
        LibreLuokaHybridServer.sPackageIdentityResolver.verifyExactGrantIdentity(
                userId, uid, packageName, signingDigest);
        GrantRecord replacement = new GrantRecord(userId, uid, packageName, signingDigest,
                mode, GrantStore.grantFlagsFromManagerWire(value));
        try {
            LibreLuokaHybridServer.sDurableGrantController.replaceExact(replacement);
        } catch (java.io.IOException error) {
            throw new IllegalStateException("durable exact grant commit failed", error);
        }
        int notified = AttachTransactions.dispatchPermissionResultToIdentity(
                userId, uid, packageName, signingDigest,
                replacement.flags == LibreLuokaHybridServer.FLAG_ALLOWED);
        if (notified > 0) {
            LibreLuokaHybridServer.log("updateGrantSnapshot: resolved " + notified
                    + " pending client request(s)");
        }
        if (replacement.flags != LibreLuokaHybridServer.FLAG_ALLOWED) {
            LibreLuokaHybridServer.revokeCleanupForPackage(userId, uid, packageName);
        }
        LibreLuokaHybridServer.log("updateGrantSnapshot: package=" + packageName + " uid=" + uid
                + " user=" + userId + " mode=" + mode + " value=" + value);
        if (reply != null) reply.writeNoException();
        return true;
    }

    static boolean handleDispatchPackageChanged(Parcel data, Parcel reply) {
        data.enforceInterface(LibreLuokaHybridServer.DESCRIPTOR);
        LibreLuokaHybridServer.enforceManagerPermission();
        android.content.Intent intent;
        try {
            int hasIntent = data.readInt();
            if (hasIntent != 1) throw new IllegalArgumentException("package intent missing");
            intent = android.content.Intent.CREATOR.createFromParcel(data);
        } catch (Exception e) {
            throw new IllegalArgumentException("malformed package intent", e);
        }

        String action = intent.getAction();
        android.net.Uri uriData = intent.getData();
        boolean supported = android.content.Intent.ACTION_PACKAGE_ADDED.equals(action)
                || android.content.Intent.ACTION_PACKAGE_REMOVED.equals(action)
                || android.content.Intent.ACTION_PACKAGE_FULLY_REMOVED.equals(action)
                || android.content.Intent.ACTION_PACKAGE_REPLACED.equals(action);
        if (!supported) throw new IllegalArgumentException("unsupported package action: " + action);
        if (uriData == null || !"package".equals(uriData.getScheme())
                || uriData.getSchemeSpecificPart() == null
                || uriData.getSchemeSpecificPart().isEmpty()) {
            throw new IllegalArgumentException("invalid package URI");
        }
        String pkg = uriData.getSchemeSpecificPart();
        int uid = intent.getIntExtra("android.intent.extra.UID", -1);
        boolean replacing = intent.getBooleanExtra("android.intent.extra.REPLACING", false);
        if (uid < 0) throw new IllegalArgumentException("package event UID missing");

        ClientAccessPolicy.PackageChangeKind changeKind;
        if (android.content.Intent.ACTION_PACKAGE_ADDED.equals(action)) {
            changeKind = ClientAccessPolicy.PackageChangeKind.ADDED;
        } else if (android.content.Intent.ACTION_PACKAGE_REPLACED.equals(action)) {
            changeKind = ClientAccessPolicy.PackageChangeKind.REPLACED;
        } else if (android.content.Intent.ACTION_PACKAGE_FULLY_REMOVED.equals(action)) {
            changeKind = ClientAccessPolicy.PackageChangeKind.FULLY_REMOVED;
        } else {
            changeKind = ClientAccessPolicy.PackageChangeKind.REMOVED;
        }
        ClientAccessPolicy.PackageChangeResult outcome =
                LibreLuokaHybridServer.sClientAccessPolicy.applyPackageChange(
                        changeKind, pkg, uid, replacing,
                        LibreLuokaHybridServer.sPackageIdentityResolver,
                        LibreLuokaHybridServer::forceStopPackage);
        LibreLuokaHybridServer.log("dispatchPackageChanged: action=" + action + " pkg=" + pkg
                + " uid=" + outcome.uid + " replacing=" + replacing);
        if (outcome.purgedGrants) {
            LibreLuokaHybridServer.log("dispatchPackageChanged: purged grants for uid="
                    + outcome.uid + " pkg=" + pkg);
        } else if (changeKind == ClientAccessPolicy.PackageChangeKind.REPLACED) {
            LibreLuokaHybridServer.log("dispatchPackageChanged: package replaced pkg=" + pkg
                    + " — grants remain digest-scoped (new signature fails"
                    + " closed); destroyed " + outcome.destroyedUserServices
                    + " User Service(s)");
        }

        if (reply != null) reply.writeNoException();
        LibreLuokaHybridServer.requestProviderRedelivery();
        return true;
    }
}
