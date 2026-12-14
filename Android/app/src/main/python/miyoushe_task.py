"""米游社虚拟屏自动化：三游戏签到 / 战绩浏览。

复用三月七设备端服务的 create_display / launch / tap / swipe / frame 协议，
用仓库自带的 RapidOCR 做文字命中，不写死任何按钮坐标、不假设图标顺序。
所有动作都发生在虚拟屏上，手机主屏不受影响。
"""
import json
import os
import sys
import time

from PIL import Image

# 米游社是竖屏 App，虚拟屏按 720x1600 建，不沿用游戏的 1280x720。
WIDTH, HEIGHT, DPI = 720, 1600, 320
PACKAGE = "com.mihoyo.hyperion"

BOARDS = (
    ("原神", ("原神",), ("签到福利", "签到")),
    ("崩坏：星穹铁道", ("崩坏：星穹铁道", "崩坏:星穹铁道", "星穹铁道"), ("签到",)),
    ("绝区零", ("绝区", "绝区零"), ("签到",)),
)

# 公告 / 成功弹窗：认子串，点弹窗下方居中的 X，不碰弹窗里的内容。
OVERLAY_WORDS = ("公告", "签到成功", "恭喜你", "今日签到成功", "更新")
SUCCESS_WORDS = ("签到成功", "今日签到成功", "领取成功")
ALREADY_WORDS = ("已签到", "已领取", "今日已签")
TAB_WORDS = ("原神", "崩坏", "绝区")
RECORD_WORDS = ("战绩", "观测枢", "工具箱", "情报站")
FORBIDDEN_WORDS = ("补签", "签到提醒", "签到通知", "官方企业微信", "点击查看")


def _log(bridge, text):
    try:
        bridge.log(int(time.time() * 1000), "INFO", "MIYOUSHE", text, False)
    except Exception:
        pass


def _result(bridge, payload):
    try:
        bridge.result(json.dumps(payload, ensure_ascii=False))
    except Exception:
        pass


class Screen:
    """设备端服务的一层薄封装：每次操作后重新取帧并做 OCR。"""

    def __init__(self, bridge, port, token):
        from module.game.adb_transport import ServiceClient
        from module.ocr import ocr
        from android_task import _ocr_parameters

        self.bridge = bridge
        self.client = ServiceClient(port, token)
        self.client.late_reply_grace = 8.0
        bridge.ocrStarting()
        started = time.monotonic()
        ocr.instance_ocr(force_onnx=True, runtime_params=_ocr_parameters())
        self.ocr = ocr
        bridge.ocrReady(round((time.monotonic() - started) * 1000))
        header, _ = self.client.request("create_display", width=WIDTH, height=HEIGHT, dpi=DPI)
        self.display_id = header["display_id"]
        _log(bridge, f"已创建 {WIDTH}x{HEIGHT} 竖屏虚拟屏 display={self.display_id}")
        bridge.displayReady(self.display_id)

    def request(self, cmd, **params):
        header, payload = self.client.request(cmd, **params)
        if not header.get("ok"):
            raise RuntimeError(f"{cmd} 失败：{(header.get('error') or {}).get('message', '未知错误')}")
        return header, payload

    def launch(self):
        # 不指定 Activity，交给设备端 resolveLauncherComponent 找米游社入口。
        self.request("launch", package=PACKAGE, display_id=self.display_id, wait=False, timeout_ms=15000)
        time.sleep(4)

    def frame(self, *, fresh=False):
        params = dict(crop=[0, 0, WIDTH, HEIGHT], encoding="rgb", min_seq=0, allow_stale=True, timeout_ms=1000)
        if fresh:
            params["allow_stale"] = False
            params["min_seq"] = 1
        header, payload = self.request("frame", **params)
        if len(payload) != WIDTH * HEIGHT * 3:
            raise RuntimeError("设备端返回的帧尺寸不对")
        return Image.frombytes("RGB", (WIDTH, HEIGHT), bytes(payload))

    def raw_lines(self, image=None):
        """保留 OCR 行的左右边界：图标栏常被识别成一整行，按文字位置插值才能点到正确图标。"""
        import numpy as np
        img = image if image is not None else self.frame()
        try:
            found = self.ocr.recognize_multi_lines(np.asarray(img)) or []
        except Exception as error:
            _log(self.bridge, f"OCR 识别失败：{error}")
            return []
        out = []
        for box, (text, score) in found:
            if not text:
                continue
            xs = [float(p[0]) for p in box]
            ys = [float(p[1]) for p in box]
            out.append((text, min(xs), max(xs), sum(ys) / len(ys)))
        return out

    @staticmethod
    def as_lines(raw):
        return [(t, ((x1 + x2) / 2, y)) for t, x1, x2, y in raw]

    def lines(self, image=None):
        return self.as_lines(self.raw_lines(image))

    @staticmethod
    def find(lines, words, *, include=True, top=None, max_len=None, prefer_exact=False):
        for word in words:
            hits = []
            for text, (x, y) in lines:
                matched = word in text if include else text == word
                if matched and (top is None or y <= top) and (max_len is None or len(text) <= max_len):
                    hits.append((text, x, y))
            if prefer_exact:
                for hit in hits:
                    if hit[0].strip() == word:
                        return hit
            if hits:
                return hits[0]
        return None

    def tap(self, x, y, *, reason=""):
        x = max(1.0, min(WIDTH - 2.0, float(x)))
        y = max(1.0, min(HEIGHT - 2.0, float(y)))
        self.request("tap", x=x, y=y, display_id=self.display_id, duration_ms=60)
        if reason:
            _log(self.bridge, f"点击「{reason}」({int(x)}, {int(y)})")
        time.sleep(1.2)

    def swipe(self, x1, y1, x2, y2, *, duration_ms=400, reason=""):
        self.request("swipe", points=[[x1, y1], [x2, y2]], duration_ms=duration_ms,
                     display_id=self.display_id)
        if reason:
            _log(self.bridge, reason)
        time.sleep(1.2)

    def back(self):
        self.request("key", keycode="BACK", display_id=self.display_id)
        time.sleep(1.2)

    def close(self):
        try:
            self.request("stop_app", package=PACKAGE, display_id=self.display_id)
        except Exception:
            pass
        try:
            self.request("release_display")
        except Exception:
            pass
        try:
            self.client.close()
        except Exception:
            pass


def _dismiss_overlay(screen, lines, *, limit=3):
    """公告 / 成功弹窗：点弹窗下方居中的 X，最多几次，绝不点弹窗里的广告。"""
    for _ in range(limit):
        hit = Screen.find(lines, OVERLAY_WORDS)
        if hit is None:
            return lines
        text, _, y = hit
        _log(screen.bridge, f"发现弹窗「{text}」，点下方居中的 X 关掉")
        # 公告框在屏幕中部，X 在框底再往下一点；用弹窗文字的 y 作锚点。
        screen.tap(WIDTH / 2, min(HEIGHT - 60, y + 430))
        lines = screen.lines()
    return lines


def _switch_board(screen, lines, board):
    _, words, _ = board
    # 板块名文字在顶部 y≈145（720x1600），滑动也贴着这一行，别去 0.075 那条空白带。
    row = HEIGHT * 0.09

    def locate(ls):
        return Screen.find(ls, words, top=HEIGHT * 0.16, prefer_exact=True)

    def enter(hit):
        _, x, y = hit
        screen.tap(x, y, reason=words[0])
        return True

    hit = locate(lines)
    if hit is not None:
        return enter(hit)
    # 绝区零可能排在板块条最右侧：先滑回最左，再逐屏向左找，方向要能来回都覆盖。
    for _ in range(3):
        screen.swipe(WIDTH * 0.2, row, WIDTH * 0.85, row,
                     reason="把顶部板块条滑回最左")
        lines = screen.lines()
        hit = locate(lines)
        if hit is not None:
            return enter(hit)
    for _ in range(6):
        screen.swipe(WIDTH * 0.85, row, WIDTH * 0.2, row,
                     reason="横滑顶部板块条找板块")
        lines = screen.lines()
        hit = locate(lines)
        if hit is not None:
            return enter(hit)
    return False


def _find_icon(screen, lines, words):
    """图标栏可横滑，签到图标固定在靠左区段；先滑回最左，再最多补滑一轮。"""
    for _ in range(2):
        screen.swipe(WIDTH * 0.15, HEIGHT * 0.15, WIDTH * 0.9, HEIGHT * 0.15,
                     reason="把功能图标栏滑回最左")
    for attempt in range(3):
        raw = screen.raw_lines()
        lines = Screen.as_lines(raw)
        for word in words:
            # 短文本才是图标下的标签；整行合并的长文本留到下面按字符位置插值。
            hit = Screen.find(lines, (word,), top=HEIGHT * 0.30, max_len=14, prefer_exact=True)
            if hit is not None:
                text, x, y = hit
                if any(bad in text for bad in FORBIDDEN_WORDS):
                    continue
                return text, x, max(40, y - 70), lines
        for text, x1, x2, y in raw:
            if y > HEIGHT * 0.30 or any(bad in text for bad in FORBIDDEN_WORDS):
                continue
            for word in words:
                idx = text.find(word)
                if idx >= 0:
                    # OCR 把整排图标名拼成一行时，按词在行内的比例还原它的横坐标。
                    ratio = (idx + len(word) / 2) / max(1, len(text))
                    x = x1 + (x2 - x1) * ratio
                    return text[:20], x, max(40, y - 70), lines
        if attempt == 2:
            break
        screen.swipe(WIDTH * 0.85, HEIGHT * 0.15, WIDTH * 0.15, HEIGHT * 0.15,
                     reason="图标栏向右滑一屏再找签到")
    return None, 0, 0, lines


def _highlight_center(image):
    """签到日历里当天格子是橙/黄高亮；找最大一块高亮色的中心，避开顶部图标。"""
    small = image.resize((WIDTH // 4, HEIGHT // 4))
    pixels = small.load()
    xs, ys = [], []
    for py in range(int(small.height * 0.15), small.height):
        for px in range(small.width):
            r, g, b = pixels[px, py][:3]
            if r > 190 and 90 < g < 230 and b < 130 and r - b > 90:
                xs.append(px * 4)
                ys.append(py * 4)
    if len(xs) < 24:
        return None
    # 取密集区而不是全屏均值，避免把广告横幅算进来。
    xs.sort()
    ys.sort()
    return xs[len(xs) // 2], ys[len(ys) // 2]


def _checkin_board(screen, board, report):
    name, _, icon_words = board
    lines = screen.lines()
    lines = _dismiss_overlay(screen, lines)
    if not _switch_board(screen, lines, board):
        report.append({"board": name, "ok": False, "reason": "没找到板块入口"})
        _log(screen.bridge, f"{name}：没找到板块入口，跳过")
        return
    lines = _dismiss_overlay(screen, screen.lines())
    text, x, y, lines = _find_icon(screen, lines, icon_words)
    if text is None:
        report.append({"board": name, "ok": False, "reason": "图标栏里没找到签到"})
        _log(screen.bridge, f"{name}：图标栏里没找到签到，跳过")
        return
    screen.tap(x, y, reason=text)
    lines = _dismiss_overlay(screen, screen.lines())

    if Screen.find(lines, ALREADY_WORDS) is not None:
        report.append({"board": name, "ok": True, "reason": "今日已签到"})
        _log(screen.bridge, f"{name}：今日已签到")
        screen.back()
        return

    # 签到页：点当天高亮格子（找不到就找「签到」文字兜底）。
    image = screen.frame()
    point = _highlight_center(image)
    cumulative = any("已累计签到" in t for t, _ in lines)
    already_hint = Screen.find(lines, ALREADY_WORDS) is not None or cumulative
    if point is not None:
        screen.tap(point[0], point[1], reason="当天签到格子")
    elif already_hint:
        # 今天已经签过：日历不再有橙色高亮格子，不该报成「没找到可点的地方」。
        report.append({"board": name, "ok": True, "reason": "今日已签到"})
        _log(screen.bridge, f"{name}：今日已签到")
        screen.back()
        return
    else:
        hit = Screen.find(lines, ("立即签到", "签到", "领取"), include=True, max_len=14)
        if hit is not None:
            _, hx, hy = hit
            screen.tap(hx, hy, reason=hit[0])
        else:
            report.append({"board": name, "ok": False, "reason": "签到页没找到可点的地方"})
            _log(screen.bridge, f"{name}：签到页没找到可点的地方")
            screen.back()
            return
    lines = screen.lines()
    success = Screen.find(lines, SUCCESS_WORDS) is not None
    _dismiss_overlay(screen, lines)
    after = screen.lines()
    confirmed = success or Screen.find(after, ALREADY_WORDS) is not None
    report.append({"board": name, "ok": confirmed,
                   "reason": "签到成功" if confirmed else "没确认到成功提示"})
    _log(screen.bridge, f"{name}：{'签到成功' if confirmed else '没确认到成功提示'}")
    screen.back()


def _record_board(screen, board, report):
    """战绩：同一排图标栏右滑一屏就有，打开后把页面上读到的文字回传展示。"""
    name, _, _ = board
    lines = _dismiss_overlay(screen, screen.lines())
    if not _switch_board(screen, lines, board):
        report.append({"board": name, "ok": False, "lines": [], "reason": "没找到板块入口"})
        return
    screen.swipe(WIDTH * 0.85, HEIGHT * 0.15, WIDTH * 0.15, HEIGHT * 0.15,
                 reason="图标栏右滑一屏找战绩")
    lines = _dismiss_overlay(screen, screen.lines())
    hit = Screen.find(lines, RECORD_WORDS, top=HEIGHT * 0.26)
    if hit is None:
        report.append({"board": name, "ok": False, "lines": [], "reason": "右滑后没找到战绩入口"})
        return
    text, x, y = hit
    screen.tap(x, max(40, y - 70), reason=text)
    lines = _dismiss_overlay(screen, screen.lines())
    # 长页向下翻两屏，把能看见的战绩文字都读回来。
    collected = [t for t, _ in lines]
    for _ in range(2):
        screen.swipe(WIDTH * 0.5, HEIGHT * 0.8, WIDTH * 0.5, HEIGHT * 0.3, reason="战绩页向下翻")
        collected += [t for t, _ in _dismiss_overlay(screen, screen.lines())]
    seen, unique = set(), []
    for text in collected:
        if text not in seen:
            seen.add(text)
            unique.append(text)
    report.append({"board": name, "ok": bool(unique), "lines": unique[:120],
                   "reason": "战绩页文字已读取" if unique else "战绩页没读到文字"})
    _log(screen.bridge, f"{name}：战绩页读到 {len(unique)} 行文字")
    screen.back()


def run(workdir, port, token, mode, bridge):
    os.chdir(workdir)
    if workdir not in sys.path:
        sys.path.insert(0, workdir)
    screen = None
    try:
        screen = Screen(bridge, port, token)
        screen.launch()
        _dismiss_overlay(screen, screen.lines())
        report = []
        action = _record_board if mode == "record" else _checkin_board
        for board in BOARDS:
            if bridge.isCancelled():
                break
            _log(bridge, f"开始处理 {board[0]}")
            try:
                action(screen, board, report)
            except Exception as error:
                report.append({"board": board[0], "ok": False, "reason": str(error)[:160]})
                _log(bridge, f"{board[0]} 出错：{error}")
                try:
                    screen.back()
                except Exception:
                    pass
        _result(bridge, {"mode": mode, "boards": report})
        return "success"
    except Exception as error:
        _log(bridge, f"米游社自动化失败：{error}")
        _result(bridge, {"mode": mode, "boards": [], "error": str(error)[:200]})
        return "runtime_error"
    finally:
        if screen is not None:
            screen.close()
