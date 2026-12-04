# AIM-9X 兼容（2026-12-03）

面包新增 aim_9x_rack / aim_9x_tanshe。MianbaoAircraftCompat 的单架/实体表映射到已有 CLOSE，继续复用红外锁定、机动/速度、发射和数学/超视距链。多架由面包侧可选桥接按实际槽位返回 CLOSE。

用户暂缓独立配置界面，MissileSettings.model 复用 closemissile_1tanshe；MianbaoMissileFlightProfile.of 同时归一数学/远程代理收到的原始实体ID，保持原格斗弹动力/烟效与已有设置一致。不要新增不同的默认性能。FireControlTooltipHandler 和语言资源补新型号提示。

爆炸继续经过面包 FireControlWeaponExplosionMixin 包装 MianbaoMissileDetonation；总开关关闭只保护方块，伤害和效果保留，不另加绕过开关的爆炸实现。

验证与完整源/资源/挂架接入详见 E:/Codex/mianbao/mianbaos_modernwarfare/AIM_9X_2026-12-03.md。火控正式包与面包正式包分别在隔离目录构建，不能混入验证类、测试Mixin、面包或Sable实现。
