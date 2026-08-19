# Copyright 2026 Google LLC
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""
Tests for the frontend app fixture, its probes and its display formatters
"""

import unittest

from frontend.tests.constants import (
    CLUSTER_NAME,
    POD_ZONE,
    VERSION,
    create_test_app,
    example_timestamp,
    patched_environment,
)


class FrontendTestCase(unittest.TestCase):
    """Base case wiring a frontend test client to a mocked environment"""

    def setUp(self):
        """Build the app with its environment, key file and metadata mocked"""
        environment = patched_environment()
        environment.start()
        self.addCleanup(environment.stop)
        self.app = create_test_app()
        self.test_app = self.app.test_client()


class TestFrontendProbes(FrontendTestCase):
    """Test cases for the frontend's version and health endpoints"""

    def test_version_reports_the_configured_version(self):
        """test the version endpoint reports VERSION"""
        response = self.test_app.get('/version')
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.data.decode('utf-8'), VERSION)

    def test_readiness_reports_ok(self):
        """test the readiness probe"""
        response = self.test_app.get('/ready')
        self.assertEqual(response.status_code, 200)
        self.assertEqual(response.data, b'ok')

    def test_whereami_reports_cluster_pod_and_zone(self):
        """test the whereami endpoint names the cluster and zone"""
        response = self.test_app.get('/whereami')
        self.assertEqual(response.status_code, 200)
        body = response.data.decode('utf-8')
        self.assertIn(CLUSTER_NAME, body)
        self.assertIn(POD_ZONE, body)


class TestFrontendFormatters(FrontendTestCase):
    """Test cases for the currency and timestamp display formatters"""

    def setUp(self):
        super().setUp()
        self.format_currency = self.app.jinja_env.globals['format_currency']
        self.format_day = self.app.jinja_env.globals['format_timestamp_day']
        self.format_month = \
            self.app.jinja_env.globals['format_timestamp_month']

    def test_format_currency_renders_cents_as_dollars(self):
        """test amounts in cents render as dollar amounts"""
        self.assertEqual(self.format_currency(0), '$0.00')
        self.assertEqual(self.format_currency(1), '$0.01')
        self.assertEqual(self.format_currency(123456), '$1,234.56')

    def test_format_currency_renders_debits_as_negative(self):
        """test a negative amount keeps its sign outside the dollar sign"""
        self.assertEqual(self.format_currency(-123456), '-$1,234.56')

    def test_format_currency_renders_missing_amount_as_placeholder(self):
        """test an absent balance is not rendered as zero"""
        self.assertEqual(self.format_currency(None), '$---')

    def test_format_timestamp_splits_day_and_month(self):
        """test a ledger timestamp renders as its day and month parts"""
        timestamp = '2020-09-15T10:11:12.123456+00:00'
        self.assertEqual(self.format_day(timestamp), '15')
        self.assertEqual(self.format_month(timestamp), 'Sep')

    def test_format_timestamp_accepts_ledger_timestamps(self):
        """test the formatters parse the timestamps the ledger emits"""
        timestamp = example_timestamp()
        self.assertEqual(len(self.format_day(timestamp)), 2)
        self.assertEqual(len(self.format_month(timestamp)), 3)


if __name__ == '__main__':
    unittest.main()
