#!/usr/bin/env bash
set -euo pipefail

repo_root="$(git rev-parse --show-toplevel)"
cd "$repo_root"
out="build/java-tests"
rm -rf "$out"
mkdir -p "$out"

pkg_src="src/server/java/io/github/libreluoka/server"
pkg_test="tests/java/io/github/libreluoka/server"

javac --release 11 -d "$out" \
  "$pkg_src/BoundedSerialExecutor.java" \
  "$pkg_src/ClientAccessPolicy.java" \
  "$pkg_src/ClientGrantState.java" \
  "$pkg_src/ClientRegistry.java" \
  "$pkg_src/ScriptRpcJson.java" \
  "$pkg_src/ScriptRpcDispatcher.java" \
  "$pkg_src/DeploymentFiles.java" \
  "$pkg_src/DurableGrantController.java" \
  "$pkg_src/GrantRecord.java" \
  "$pkg_src/GrantPersistence.java" \
  "$pkg_src/GrantSource.java" \
  "$pkg_src/GrantStore.java" \
  "$pkg_src/ManagerIdentity.java" \
  "$pkg_src/NativeLibrary.java" \
  "$pkg_src/OwnedChildController.java" \
  "$pkg_src/PackageIdentityResolver.java" \
  "$pkg_src/PendingPermissionRequestStore.java" \
  "$pkg_src/ProcessDrainer.java" \
  "$pkg_src/ProcessGroup.java" \
  "$pkg_src/ProviderRedeliveryLoop.java" \
  "$pkg_src/RishCommand.java" \
  "$pkg_src/ServerConfig.java" \
  "$pkg_src/ServerMode.java" \
  "$pkg_src/ServiceConstructor.java" \
  "$pkg_src/UserServiceLaunchCommand.java" \
  "$pkg_src/UserServiceController.java" \
  "$pkg_src/UserServiceRetirementPolicy.java" \
  "$pkg_test/BoundedSerialExecutorTest.java" \
  "$pkg_test/ClientAccessPolicyTest.java" \
  "$pkg_test/ClientGrantStateTest.java" \
  "$pkg_test/ClientRegistryTest.java" \
  "$pkg_test/ScriptRpcDispatcherTest.java" \
  "$pkg_test/DeploymentFilesTest.java" \
  "$pkg_test/DurableGrantControllerTest.java" \
  "$pkg_test/GrantPersistenceTest.java" \
  "$pkg_test/GrantSourceTest.java" \
  "$pkg_test/GrantStoreTest.java" \
  "$pkg_test/ManagerIdentityTest.java" \
  "$pkg_test/OwnedChildControllerTest.java" \
  "$pkg_test/PackageIdentityResolverTest.java" \
  "$pkg_test/PendingPermissionRequestStoreTest.java" \
  "$pkg_test/ProcessDrainerTest.java" \
  "$pkg_test/ProcessGroupTest.java" \
  "$pkg_test/ProviderRedeliveryLoopTest.java" \
  "$pkg_test/RishCommandTest.java" \
  "$pkg_test/ServerConfigTest.java" \
  "$pkg_test/ServerModeTest.java" \
  "$pkg_test/ServiceConstructorTest.java" \
  "$pkg_test/UserServiceLaunchCommandTest.java" \
  "$pkg_test/UserServiceControllerTest.java" \
  "$pkg_test/UserServiceRetirementPolicyTest.java"

for test_class in \
  BoundedSerialExecutorTest \
  ClientAccessPolicyTest \
  ClientGrantStateTest \
  ClientRegistryTest \
  ScriptRpcDispatcherTest \
  DeploymentFilesTest \
  DurableGrantControllerTest \
  GrantPersistenceTest \
  GrantSourceTest \
  GrantStoreTest \
  ManagerIdentityTest \
  OwnedChildControllerTest \
  PackageIdentityResolverTest \
  PendingPermissionRequestStoreTest \
  ProcessDrainerTest \
  ProcessGroupTest \
  ProviderRedeliveryLoopTest \
  RishCommandTest \
  ServerConfigTest \
  ServerModeTest \
  ServiceConstructorTest \
  UserServiceLaunchCommandTest \
  UserServiceControllerTest \
  UserServiceRetirementPolicyTest; do
  java -cp "$out" "io.github.libreluoka.server.$test_class"
done

scripts/test-naruru-start-background.sh
scripts/test-wireless-adb-start.sh
scripts/test-hybrid-min-api.sh
scripts/test-device-test-safety.sh
