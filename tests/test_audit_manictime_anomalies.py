import unittest

from scripts.audit_manictime_anomalies import aggregate_rows


class AggregateRowsTests(unittest.TestCase):
    def test_accumulates_hour_and_application_seconds_and_duplicate_key(self):
        rows = [
            (7, "2026-09-11 10:00:00", 42, "Example App", 1800),
            (7, "2026-09-11 10:00:00", 42, "Example App", 1801),
        ]

        hours, keys, applications, unmapped, negative = aggregate_rows(rows)

        self.assertEqual(hours["2026-09-11 10:00:00"], [2, 3601])
        self.assertEqual(applications["2026-09-11 10:00:00"][(42, "Example App")], [2, 3601])
        self.assertEqual(keys[("2026-09-11 10:00:00", 7, 42)], 2)
        self.assertEqual((unmapped, negative), (0, 0))


if __name__ == "__main__":
    unittest.main()
