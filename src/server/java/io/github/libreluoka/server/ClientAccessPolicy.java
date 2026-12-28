package io.github.libreluoka.server;

import java.io.IOException;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Enforces attach and active-grant authorization checks, trusted manager verification,
 * and fail-closed revocation cleanup across client processes and package lifecycle changes.
 */
final class ClientAccessPolicy<C> {
    enum PackageChangeKind {
        ADDED,
        REPLACED,
        REMOVED,
        FULLY_REMOVED
    }

    static final class AttachDecision {
        final int decision;
        final boolean trustedManager;
        final boolean permissionGranted;
        final boolean shouldShowRationale;

        AttachDecision(int decision, boolean trustedManager,
                boolean permissionGranted, boolean shouldShowRationale) {
            this.decision = decision;
            this.trustedManager = trustedManager;
            this.permissionGranted = permissionGranted;
            this.shouldShowRationale = shouldShowRationale;
        }
    }

    static final class PackageChangeResult {
        final int userId;
        final int uid;
        final boolean purgedGrants;
        final int destroyedUserServices;

        PackageChangeResult(int userId, int uid, boolean purgedGrants,
                int destroyedUserServices) {
            this.userId = userId;
            this.uid = uid;
            this.purgedGrants = purgedGrants;
            this.destroyedUserServices = destroyedUserServices;
        }
    }

    private final ClientRegistry<C> clientRegistry;
    private final GrantStore grantStore;
    private final Supplier<DurableGrantController> durableGrantController;
    private final OwnedChildController remoteProcesses;
    private final UserServiceController<?, ?, ?> userServices;
    private final ManagerIdentity managerIdentity;
    private final String managerPackage;
    private final ManagerIdentity.Resolver managerResolver;
    private final IntSupplier serverModeSupplier;
    private final BiConsumer<Integer, Integer> rishSessionRemover;
    private final Consumer<String> logger;

    ClientAccessPolicy(ClientRegistry<C> clientRegistry,
            GrantStore grantStore,
            Supplier<DurableGrantController> durableGrantController,
            OwnedChildController remoteProcesses,
            UserServiceController<?, ?, ?> userServices,
            ManagerIdentity managerIdentity,
            String managerPackage,
            ManagerIdentity.Resolver managerResolver,
            IntSupplier serverModeSupplier,
            BiConsumer<Integer, Integer> rishSessionRemover,
            Consumer<String> logger) {
        this.clientRegistry = clientRegistry;
        this.grantStore = grantStore;
        this.durableGrantController = durableGrantController;
        this.remoteProcesses = remoteProcesses;
        this.userServices = userServices;
        this.managerIdentity = managerIdentity;
        this.managerPackage = managerPackage;
        this.managerResolver = managerResolver;
        this.serverModeSupplier = serverModeSupplier;
        this.rishSessionRemover = rishSessionRemover;
        this.logger = logger;
    }

    AttachDecision evaluateAttach(int userId, int uid, String packageName, String signingDigest) {
        String normalizedPackage = packageName != null ? packageName : "";
        int serverMode = serverModeSupplier.getAsInt();
        int decision = grantStore.checkAttachPermission(
                userId, uid, normalizedPackage, signingDigest, serverMode);
        boolean trustedManager = isCurrentManagerIdentity(normalizedPackage, uid, signingDigest);
        boolean permissionGranted = (decision == GrantStore.DECISION_ALLOWED
                || decision == GrantStore.DECISION_ALLOWED_ONE_TIME || trustedManager);
        boolean shouldShowRationale = !trustedManager && decision == GrantStore.DECISION_DENIED;
        return new AttachDecision(decision, trustedManager, permissionGranted, shouldShowRationale);
    }

    ClientRegistry.ClientRecord<C> requireAttachedClient(int uid, int pid) {
        ClientRegistry.ClientRecord<C> record = clientRegistry.findExact(uid, pid);
        if (record == null) throw new SecurityException("caller is not attached");
        return record;
    }

    ClientRegistry.ClientRecord<C> requireAllowedClient(int uid, int pid) {
        ClientRegistry.ClientRecord<C> record = requireAttachedClient(uid, pid);
        int serverMode = serverModeSupplier.getAsInt();
        synchronized (record) {
            if (clientRegistry.findExact(uid, pid) != record) {
                throw new SecurityException("caller attachment changed");
            }
            int decision = grantStore.checkAttachPermission(record.userId, record.uid,
                    record.packageName, record.signingDigest, serverMode);
            if (!record.grantState.allows(decision == GrantStore.DECISION_ALLOWED)
                    && !isCurrentManagerIdentity(
                            record.packageName, record.uid, record.signingDigest)) {
                throw new SecurityException("caller does not hold an active grant");
            }
        }
        return record;
    }

    boolean isCallerAllowed(int uid, int pid) {
        try {
            requireAllowedClient(uid, pid);
            return true;
        } catch (SecurityException error) {
            return false;
        }
    }

    boolean isCurrentManagerIdentity(String packageName, int uid, String signingDigest) {
        return managerPackage.equals(packageName)
                && managerIdentity.isCurrent(uid, signingDigest, managerResolver);
    }

    void revokeRemoteProcesses(ClientRegistry.ClientRecord<C> record) {
        OwnedChildController.OwnerToken retired;
        synchronized (record) {
            record.grantState.clearSession();
            retired = record.processOwner;
            record.processOwner = clientRegistry.findExact(record.uid, record.pid) == record
                    ? remoteProcesses.newOwner() : null;
        }
        remoteProcesses.cleanupOwner(retired);
        if (rishSessionRemover != null) {
            rishSessionRemover.accept(record.uid, record.pid);
        }
    }

    void cleanupRemoteProcessesForUid(int uid) {
        for (ClientRegistry.ClientRecord<C> record : clientRegistry.values()) {
            if (record.uid == uid) revokeRemoteProcesses(record);
        }
    }

    void revokeUid(int userId, int uid, List<String> uidPackages,
            Runnable beforeForceStop, BiConsumer<String, Integer> forceStopPackage) {
        cleanupRemoteProcessesForUid(uid);
        userServices.revokeOwner(userId, uid);
        if (beforeForceStop != null) beforeForceStop.run();
        for (String pkg : uidPackages) {
            forceStopPackage.accept(pkg, userId);
        }
    }

    void revokePackage(int userId, int uid, String packageName,
            Runnable beforeForceStop, BiConsumer<String, Integer> forceStopPackage) {
        for (ClientRegistry.ClientRecord<C> record : clientRegistry.values()) {
            if (record.uid == uid && packageName.equals(record.packageName)) {
                revokeRemoteProcesses(record);
            }
        }
        userServices.revokeOwnerPackage(userId, uid, packageName);
        if (beforeForceStop != null) beforeForceStop.run();
        forceStopPackage.accept(packageName, userId);
    }

    PackageChangeResult applyPackageChange(PackageChangeKind kind, String packageName,
            int reportedUid, boolean replacing, PackageIdentityResolver identityResolver,
            BiConsumer<String, Integer> forceStopPackage) {
        int uid = reportedUid;
        int userId = uid / 100000;
        boolean removed = kind == PackageChangeKind.REMOVED
                || kind == PackageChangeKind.FULLY_REMOVED;
        if (!removed) {
            try {
                int resolvedUid = identityResolver.getPackageUid(packageName, userId);
                if (resolvedUid >= 0) uid = resolvedUid;
            } catch (Exception error) {
                log("dispatchPackageChanged: package identity unavailable for "
                        + packageName + ": " + error.getMessage());
            }
        }
        userId = uid / 100000;

        if (uid >= 0 && removed && !replacing) {
            DurableGrantController controller = durableGrantController.get();
            if (controller != null) {
                try {
                    controller.removePackage(userId, uid, packageName);
                } catch (IOException e) {
                    throw new IllegalStateException("package grant removal failed", e);
                }
            }
            cleanupRemoteProcessesForUid(uid);
            int destroyed = userServices.packageReplaced(packageName);
            forceStopPackage.accept(packageName, userId);
            return new PackageChangeResult(userId, uid, true, destroyed);
        }
        if (kind == PackageChangeKind.REPLACED) {
            cleanupRemoteProcessesForUid(uid);
            int destroyed = userServices.packageReplaced(packageName);
            return new PackageChangeResult(userId, uid, false, destroyed);
        }
        return new PackageChangeResult(userId, uid, false, 0);
    }

    private void log(String message) {
        if (logger != null) logger.accept(message);
    }
}
