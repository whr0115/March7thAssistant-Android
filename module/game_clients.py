"""安卓设备上能运行的游戏客户端。界面选项、环境检查和启动参数都从这份清单读取。

以后支持其他客户端时，在这里补全包名和 Activity、把 available 改成 True，
并同步 Android App 的 GameClient.kt（tests/test_tasks/test_android_entry.py 会对照）。
放在 module/game 包外，界面可见性和搜索索引导入它时不会加载配置和控制器。
"""
from dataclasses import dataclass


@dataclass(frozen=True)
class AdbGameClient:
    """id 写入配置 adb_game_client。label、title 是中文原文，显示时再 tr()。"""

    id: str
    label: str
    title: str
    package: str | None
    launch_activity: str | None
    main_activities: tuple[str, ...]
    cloud: bool = False
    # 所属服务器：cn 或 global。兑换码、每日刷新时间等按它区分。
    server: str = "cn"
    # False 时界面里显示为灰色，配置里写了也不能运行。
    available: bool = True
    # 第三方云玩 App 的入口 Activity 不固定：启动只给包名、由设备端解析 LAUNCHER，
    # 看门狗对同包任意 Activity 都视为游戏界面（横屏串流页、弹窗页不会被误判成退出）。
    allow_any_activity: bool = False

    @property
    def component(self):
        if self.launch_activity is None:
            return None
        return f"{self.package}/{self.launch_activity}"

    def is_main_component(self, component):
        if not isinstance(component, str):
            return False
        package, _, activity = component.partition("/")
        if activity.startswith("."):
            activity = package + activity
        return package == self.package and activity in self.main_activities


GAME_CLIENTS = (
    AdbGameClient("cn", "官服", "《崩坏：星穹铁道》官服", "com.miHoYo.hkrpg", "com.mihoyo.combosdk.ComboSDKActivity",
                  ("com.mihoyo.combosdk.ComboSDKActivity",)),
    AdbGameClient("cloud", "云·星穹铁道", "《云·星穹铁道》", "com.miHoYo.cloudgames.hkrpg",
                  "com.mihoyo.cloudgame.ui.SplashActivity",
                  ("com.mihoyo.cloudgame.main.MiHoYoCloudMainActivity",
                   "com.mihoyo.gamecloud.playcenter.main.MainActivity"), cloud=True),
    AdbGameClient("taptap", "TapTap 云玩", "《崩坏：星穹铁道》TapTap 云玩", "com.taptap", None, (),
                  cloud=True, allow_any_activity=True),
    AdbGameClient("bilibili", "B 服", "《崩坏：星穹铁道》B 服", "com.miHoYo.hkrpg.bilibili",
                  "com.mihoyo.combosdk.ComboSDKActivity", ("com.mihoyo.combosdk.ComboSDKActivity",)),
    AdbGameClient("global", "国际服", "《崩坏：星穹铁道》国际服", "com.HoYoverse.hkrpgoversea",
                  "com.mihoyo.combosdk.ComboSDKActivity", ("com.mihoyo.combosdk.ComboSDKActivity",),
                  server="global"),
)
DEFAULT_GAME_CLIENT = "cn"
_BY_ID = {client.id: client for client in GAME_CLIENTS}


def find_game_client(name) -> AdbGameClient | None:
    return _BY_ID.get(name) if isinstance(name, str) else None


def get_game_client_server(config) -> str:
    client = find_game_client(getattr(config, "adb_game_client", None) or DEFAULT_GAME_CLIENT)
    return client.server if client is not None else "cn"
