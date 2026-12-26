# Changelog

## [0.1.0](https://github.com/TherBanana/nido-android/compare/v0.0.2...v0.1.0) (2026-12-24)


### Nuove funzionalità

* add the alert test through the real alarm path ([#36](https://github.com/TherBanana/nido-android/issues/36)) ([7d0fd2e](https://github.com/TherBanana/nido-android/commit/7d0fd2e76852fe09597d3e444dd31b4be44103c98b58580331e611740f4ce884))
* **app:** add the foreground service and a minimal app with simulated devices (RFC-005 M1) ([#10](https://github.com/TherBanana/nido-android/issues/10)) ([d105939](https://github.com/TherBanana/nido-android/commit/d1059395d8aa3d8f7942eb7db8731e6b384dbc4e04218e7fd796dce749f5f924))
* **ble:** add the Android GATT driver ([#28](https://github.com/TherBanana/nido-android/issues/28)) ([b039878](https://github.com/TherBanana/nido-android/commit/b03987820ca7a426b9df31ee25f6e4df2cd33ead4cce5964ab006d894a3e5f39))
* **ble:** add the GATT session and the persistent reconnection ([#27](https://github.com/TherBanana/nido-android/issues/27)) ([24c4551](https://github.com/TherBanana/nido-android/commit/24c4551ef0c7fc3d5fb551fba26e256d20ee4bc50ee713317985cd9581df534e))
* **ble:** cover the liveness probe with a system alarm during a session ([#33](https://github.com/TherBanana/nido-android/issues/33)) ([ea8f492](https://github.com/TherBanana/nido-android/commit/ea8f492bed6a7e7fe6030c01301b7381d6f8fbe0667601335881587bad62ee5d))
* **ble:** take the liveness probe from the device profile ([#32](https://github.com/TherBanana/nido-android/issues/32)) ([a777def](https://github.com/TherBanana/nido-android/commit/a777def6262d8fb2d69f66b93c9ad713b73048666f1252d85cd638eb930127b3))
* close heartbeat links that stay silent ([#38](https://github.com/TherBanana/nido-android/issues/38)) ([64282e3](https://github.com/TherBanana/nido-android/commit/64282e3475c04c3b7a07a42c710fe364a1bb9e92f2c7f007388f463433f7f8fe))
* **companion-association:** add CDM association and presence with a measuring probe ([#22](https://github.com/TherBanana/nido-android/issues/22)) ([a350eb5](https://github.com/TherBanana/nido-android/commit/a350eb5ebdc308a183d1335e3cdaba71a932b60755598b5ab0160619b7375bae))
* **delivery:** deliver alarms with sound, vibration and notifications ([#30](https://github.com/TherBanana/nido-android/issues/30)) ([e8d935e](https://github.com/TherBanana/nido-android/commit/e8d935ef5441b432c54aa8823a8dc06b62ac8b17af83c9b4cf69c902e8e38ee6))
* **monitoring-coordinator:** add the coordinator, readiness and device configuration (RFC-005 M1) ([#9](https://github.com/TherBanana/nido-android/issues/9)) ([c1e2b48](https://github.com/TherBanana/nido-android/commit/c1e2b487c604713209fa184fe4bc8298b81d838505cf43cf66b6d0647ee763b6))
* **presence-probe:** measure the continuous service strategy ([#24](https://github.com/TherBanana/nido-android/issues/24)) ([30bdf78](https://github.com/TherBanana/nido-android/commit/30bdf78f184e09e35887479ce1ee02cf8b7676a7819956087556325b6a5108b7))
* **recovery:** add the Gradle build, RoomStateStore and process history (RFC-005 M1) ([#7](https://github.com/TherBanana/nido-android/issues/7)) ([cf711e9](https://github.com/TherBanana/nido-android/commit/cf711e94f1448202a717c9055e48d7d8f9ee93ce5a935b0e1a526dbf9a059874))
* **service:** keep engine deadlines while the CPU sleeps ([#29](https://github.com/TherBanana/nido-android/issues/29)) ([eb78fc7](https://github.com/TherBanana/nido-android/commit/eb78fc720443dafb093c1aa47dd7479f6085e09c39be1ab6684769ee027590c1))
* **test-peripheral:** add a generic BLE peripheral for the M2 measurements ([#20](https://github.com/TherBanana/nido-android/issues/20)) ([ee98f55](https://github.com/TherBanana/nido-android/commit/ee98f55f7d8ac8dae94620b5923f2ac139b847f9927365c77d5fb77ba7a37b90))
* **travel-context:** translate activity and speed into the phone motion ([#19](https://github.com/TherBanana/nido-android/issues/19)) ([3b50a82](https://github.com/TherBanana/nido-android/commit/3b50a823ea2eef5ccdd2ec205026d23a665ef0571ab1118c12dcbab15e170054))
* **travel-probe:** compare the travel context sources ([#25](https://github.com/TherBanana/nido-android/issues/25)) ([f201235](https://github.com/TherBanana/nido-android/commit/f201235231c68d1f5c168cf39ced52bf77e5c48180b0e2da3b3f5f2da3186292))


### Correzioni

* close interrupted alert tests and clear their notification ([#37](https://github.com/TherBanana/nido-android/issues/37)) ([c5edfba](https://github.com/TherBanana/nido-android/commit/c5edfba4858c5add2baa0e86bcf34fba191e32a3fdbfd7da32e8019c2e5a502e))
* **delivery:** show a low battery next to degraded monitoring ([#31](https://github.com/TherBanana/nido-android/issues/31)) ([6beeec1](https://github.com/TherBanana/nido-android/commit/6beeec1b726c47c9dc0b16ced2d2c95e0f53fd8402a98252fe809be2290ebd4d))
* **service:** keep the engine deadlines ahead of the liveness alarm ([#34](https://github.com/TherBanana/nido-android/issues/34)) ([88eae99](https://github.com/TherBanana/nido-android/commit/88eae990e2f9be635dba0be1b6fb49bae5c20f1d4b5e3c8fbea397bc82b62ea1))


### Documentazione

* point links and code owners to the TherBanana account ([#11](https://github.com/TherBanana/nido-android/issues/11)) ([d9a9eb1](https://github.com/TherBanana/nido-android/commit/d9a9eb173beb95ab589ce0efc56b3e5cf00f0123ad60452ce151f6cc9dba531c))
* **scaffolding:** propose the M2 activation plan ([#12](https://github.com/TherBanana/nido-android/issues/12)) ([dda59f9](https://github.com/TherBanana/nido-android/commit/dda59f94b61c16889baf53d79c101511dc2a2daad3822c249504efc2cbe09254))
* **scaffolding:** record the first night of the continuous service ([#26](https://github.com/TherBanana/nido-android/issues/26)) ([f7616dd](https://github.com/TherBanana/nido-android/commit/f7616dd25c21a19d00497d1b92e7c840e423e5f8888521b0688239fb13b320ef))

## [0.0.2](https://github.com/MarcelloCuoghi/nido-android/compare/v0.0.1...v0.0.2) (2026-12-22)


### Documentazione

* allinea la documentazione alle RFC 0.2 ([#5](https://github.com/MarcelloCuoghi/nido-android/issues/5)) ([b621869](https://github.com/MarcelloCuoghi/nido-android/commit/b621869d222d778a739b97d12b9f6edfdcfc6d0fa54378e6a2686bdc7c07dd84))

## 0.0.1 (2026-12-21)


### Correzioni

* **release:** start versioning at 0.0.1 ([#3](https://github.com/MarcelloCuoghi/nido-android/issues/3)) ([118b9f4](https://github.com/MarcelloCuoghi/nido-android/commit/118b9f4b2a0a31ea32773da2bac58b2cdf97b1c30571a3b1cb75b819cf155459))
* **site:** use lowercase GitHub Pages host ([57c38dd](https://github.com/MarcelloCuoghi/nido-android/commit/57c38ddef7921980af9098ebec07af1e911a78cfb3bf6334331caf0ef11fa997))


### Documentazione

* add license, community and contribution guides ([c2153a1](https://github.com/MarcelloCuoghi/nido-android/commit/c2153a1cbdcbc779ecfa8eb3a42d0cbf5cc6f13754b14e00f3e3a42af876f087))
* note SHA-256 object format requirement ([f61ad8e](https://github.com/MarcelloCuoghi/nido-android/commit/f61ad8ebd042734d78dbfae7f2b2f8c480c165a2f8d10912610f9d0b8e34e85a))

## Changelog
