import unittest

from compare_scroll_memory import COUNTERS, compare, ratio_string


def sample(test, delta=1000, width=1080):
    steps = 3
    strokes = 1000 if test == "X02" else 10000
    prefix = f"QUADERNO_H test={test} "
    return [
        prefix + f"phase=sheet width={width} height=1500 api=35 density=420 pair=12345678-1111-4444-8888-123456789abc emulated=true strokes={strokes} "
        f"points={strokes * 121} images=0 trips=1 steps={steps}",
        prefix + "phase=window trip=1 changes=8 changesDrawn=8 measured=8 measuredStatus=PASS unmeasured=0",
        prefix + "phase=memory samples=10 " + " ".join(
            f"{key}Base=2000 {key}Max={2000 + delta}" for key in COUNTERS
        ),
    ]


class ScrollMemoryTest(unittest.TestCase):
    def test_exact_threshold_uses_the_rendering_increment(self):
        self.assertEqual("9.999", ratio_string(100_000, 999_999))
        self.assertEqual("10.000", ratio_string(100_000, 1_000_000))
        for delta, result in [(9999, "below-10x"), (10000, "at-least-10x")]:
            _, rows = compare(sample("X02"), sample("X03", delta))
            self.assertEqual(len(COUNTERS), len(rows))
            for _, first, second, outcome in rows:
                self.assertEqual((1000, delta, result), (first, second, outcome))

    def test_missing_counter_and_zero_baseline_are_inconclusive(self):
        long = sample("X03")
        long[2] = long[2].replace("graphicsMax=3000", "graphicsMax=null")
        _, rows = compare(sample("X02"), long)
        self.assertIn(("graphics", 1000, None, "unknown"), rows)
        _, flat = compare(sample("X02", 0), sample("X03"))
        self.assertTrue(all(result == "unknown" for *_, result in flat))

    def test_incomplete_or_incomparable_trips_are_rejected(self):
        long = sample("X03")
        for invalid in [long[:2], long[1:], long + long, sample("X03", width=720),
                        [row.replace("changesDrawn=8", "changesDrawn=7") for row in long],
                        [row.replace("samples=10", "samples=9") for row in long]]:
            with self.assertRaises((ValueError, KeyError)):
                compare(sample("X02"), invalid)


    def test_require_the_same_pair_and_reliable_coverage(self):
        for old, new in [("api=35", "api=30"), ("density=420", "density=480"),
                         ("pair=1234", "pair=2222"), ("pair=1234", "pair=???"),
                         ("measured=8", "measured=0"), ("measuredStatus=PASS", "measuredStatus=NO_DATA")]:
            with self.assertRaises((ValueError, KeyError)):
                compare(sample("X02"), [line.replace(old, new) for line in sample("X03")])

    def test_incomplete_native_counter_is_indeterminate(self):
        missing = [line.replace("nativeBase=2000 nativeMax=3000", "nativeBase=0 nativeMax=0")
                   for line in sample("X03")]
        self.assertIn(("native", 1000, None, "unknown"), compare(sample("X02"), missing)[1])

    def test_two_hardware_steps_are_not_a_full_journey(self):
        def physical(test, steps):
            changes = 2 * steps + 2
            head, frame, memory = sample(test, width=1600)
            head = head.replace("height=1500", "height=2400").replace("emulated=true", "emulated=false")
            head = head.replace("trips=1 steps=3", f"trips=5 steps={steps}")
            frame = frame.replace("=8 ", f"={changes} ")
            memory = memory.replace("samples=10", f"samples={changes + 2}")
            return [head] + [frame.replace("trip=1", f"trip={i}") for i in range(1, 6)] + [memory]
        short = physical("X02", 19)
        compare(short, physical("X03", 200))
        with self.assertRaises(ValueError):
            compare(short, physical("X03", 2))


if __name__ == "__main__":
    unittest.main()
