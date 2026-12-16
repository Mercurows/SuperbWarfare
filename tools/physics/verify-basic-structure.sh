#!/usr/bin/env bash
# Basic physics and complete structure only; driving/operation tests belong to the user.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"
offline=(--offline --no-daemon --max-workers=4 --console=plain -Dnet.minecraftforge.gradle.check.certs=false)
tests=(
  # Current production rows cover gravity, load, suspension, zero halves and lifecycle.
  # TrackedSplitRunNativeTest uses the older joint/chase path; keep it opt-in.
  '*TrackedNativeMechanismTest' '*TrackedImplicitSuspensionTest' '*TrackedWheelTangencyTest' '*TrackedJunctionPlaneTest'
  '*TrackedIntegrationPrecisionTest'
  '*TrackedCadenceComparisonTest'
  '*VehicleSnapshotCadenceTest' '*VehicleSnapshotTimelineTest'
  '*VehicleInputTimingTest'
  '*TrackedTangentGeometryTest' '*TrackedTangentKinematicsTest' '*TrackedSubstepKernelTest'
  '*TrackedPlateProfileTest' '*TrackedContactDriveTest'
  '*TrackedClosedBeltTest.splitProductionBeltKeepsMassWithoutShortShoesOrTensioner'
  '*TrackedRigidRenderTest' '*TrackedBeltRendererTest' '*TrackedVehicleAuditTest' '*TrackedDefinitionValidationTest'
  '*TrackedRunSpecTest' '*TrackedRunGeometryTest' '*TrackedWheelMountTest'
  '*TrackedSuspensionTest' '*TrackedTerrainSamplerTest' '*TrackedTerrainTilesTest'
  '*TrackedTerrainSurfaceTest' '*TrackedTerrainFeaturesTest' '*TrackedFoldGeometryTest'
  '*TrackedCollisionDebugTest'
)
selected=()
for test in "${tests[@]}"; do selected+=(--tests "$test"); done
./gradlew test "${offline[@]}" "${selected[@]}"
./gradlew runGameTestServer -PgameTestNamespaces=sbw_physics_structure "${offline[@]}"
