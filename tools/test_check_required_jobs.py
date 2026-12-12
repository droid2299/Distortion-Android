import unittest

from check_required_jobs import valid_results


class RequiredJobGateTest(unittest.TestCase):
    def test_branch_requires_all_three_jobs(self):
        self.assertTrue(valid_results("success", "success", "success", "branch"))
        for result in ("skipped", "failure", "cancelled", ""):
            self.assertFalse(valid_results(result, "success", "success", "branch"))
            self.assertFalse(valid_results("success", result, "success", "branch"))
            self.assertFalse(valid_results("success", "success", result, "branch"))

    def test_only_tag_may_skip_debug(self):
        self.assertTrue(valid_results("success", "skipped", "success", "tag"))
        self.assertFalse(valid_results("success", "skipped", "success", "branch"))
        self.assertFalse(valid_results("success", "failure", "success", "tag"))


if __name__ == "__main__":
    unittest.main()
