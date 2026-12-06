"""Sanash mantiqini modelsiz tekshirish:  python test_counter.py"""
from counter import LineCounter


def move(lc, tid, label, ys, start=0, w=100, h=100):
    for k, y in enumerate(ys):
        lc.update(start + k, w, h, [(tid, label, 0.9, 40, y - 5, 60, y + 5)])


lc = LineCounter("h", 0.5)
move(lc, 1, "qoy", [10, 30, 45, 55, 70, 90])            # kirdi
move(lc, 2, "qozi", [20, 40, 60, 80])                   # kirdi
move(lc, 3, "echki", [20, 60, 40, 60, 80])              # kirdi, qaytdi, yana kirdi -> sof 1
move(lc, 4, "qoy", [80, 60, 40, 20])                    # chiqdi
move(lc, 5, "qoy", [10, 20, 30])                        # chiziqqa yetmadi
lc.update(100, 100, 100, [(6, "qozi", 0.4, 0, 10, 10, 20), (6, "qoy", 0.9, 0, 10, 10, 20)])
lc.update(101, 100, 100, [(6, "qozi", 0.4, 0, 70, 10, 80)])  # ovoz: qoy 0.9 > qozi 0.8 -> qoy

s = lc.summary(["qoy", "qozi", "echki"])
print(s)
assert s["turlar"]["qoy"] == {"kirdi": 2, "chiqdi": 1, "sof": 1}
assert s["turlar"]["qozi"] == {"kirdi": 1, "chiqdi": 0, "sof": 1}
assert s["turlar"]["echki"] == {"kirdi": 2, "chiqdi": 1, "sof": 1}
assert s["jami"]["sof"] == 3
print("OK")

# O'lcham bo'yicha qo'zini ajratish
lc = LineCounter("h", 0.5, lamb_ratio=0.55)
for tid in range(1, 8):                       # 7 ta katta qo'y (20x20)
    lc.update(tid * 10, 100, 100, [(tid, "qoy", 0.9, 40, 30, 60, 50)])
    lc.update(tid * 10 + 1, 100, 100, [(tid, "qoy", 0.9, 40, 60, 60, 80)])
for tid in (8, 9):                            # 2 ta kichik (10x10) -> qozi
    lc.update(tid * 10, 100, 100, [(tid, "qoy", 0.9, 45, 35, 55, 45)])
    lc.update(tid * 10 + 1, 100, 100, [(tid, "qoy", 0.9, 45, 60, 55, 70)])
lc.update(200, 100, 100, [(10, "echki", 0.9, 45, 35, 55, 45)])   # kichik echki echkiligicha qoladi
lc.update(201, 100, 100, [(10, "echki", 0.9, 45, 60, 55, 70)])
s = lc.summary(["qoy", "qozi", "echki"])
print(s)
assert s["turlar"]["qoy"]["sof"] == 7 and s["turlar"]["qozi"]["sof"] == 2 and s["turlar"]["echki"]["sof"] == 1
print("OK (o'lcham qoidasi)")
