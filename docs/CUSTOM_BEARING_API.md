# 自定义轴承控制 API

其他 NeoForge 模组可以把 Create: Fire Control 的 JAR 加为 `compileOnly` 依赖，并在游戏中安装该模组。

```java
import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingControl;

var bearing = CustomBearingControl.find(serverLevel, bearingCell).orElseThrow();
var result = bearing.setTargetAngleDegrees(15.0);
var state = bearing.state();
// 结束控制时调用 bearing.releaseTarget();
```

- `find(ServerLevel, BlockPos)` 使用轴承所在格。Sable 结构使用其存储坐标。方法在服务端主线程调用，轴承移动或卸载后重新查找。
- `state()` 返回组装与加载状态、当前角度、有效目标角度、正负限位、配置转速和当前控制来源。本体限位未启用时，限位值为负无穷和正无穷。角度用度，转速用机械动力的 RPM。
- `setTargetAngleDegrees(double)` 只控制已加载的组装结构。本体限位启用时会限制目标角度。背面接有机械动力轴时使用实际输入转速，否则使用轴承配置的转速。返回 `ACCEPTED`、`INVALID_ANGLE`、`UNAVAILABLE`、`NOT_ASSEMBLED`、`REDSTONE_ACTIVE` 或 `FLIGHT_COMPUTER_ACTIVE`。
- 机翼轴承模式开启后才接受红石控制。红石或飞控开始接管时会清除外部目标。可以用 `releaseTarget()` 主动交回控制。这个临时目标随解体或卸载清除。
- 背面机械动力单独驱动时，`state().input()` 为 `KINETIC`，输入的正负决定旋转方向。输入归零或断开时，机翼轴承模式会切换到 `REST_ANGLE` 并按配置转速回位。普通模式会保持角度，传动轴断开且没有其他输入时，控制来源为 `HOLD`。
- 火控计算机或连接显示器绑定时，`state().input()` 为 `FIRE_CONTROL`，外部指令返回 `FIRE_CONTROL_ACTIVE`。
