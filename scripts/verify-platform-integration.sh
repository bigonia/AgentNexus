#!/usr/bin/env bash
# Offline contract/state checks only: no server, device connection, audio, or database mutation.
set -euo pipefail
cd "$(dirname "$0")/.."
# Compile all production/test sources so removed APIs cannot silently break local startup.
./mvnw -o test -Dtest=PlatformIntegrationContractTest,SchemaStreamAssemblerTest,NetworkImageServiceTest,AudioCommandServiceTest,DisplaySessionServiceTest,LuaUiServiceTest,ResourceConsumptionRecoveryTest,ResourceConsumptionAdmissionTest,ResourceImageDisplayServiceTest,ResourceUploadServiceTest,SdCommandServiceTest
