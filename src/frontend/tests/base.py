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
Shared base case for the frontend tests
"""

import unittest

from frontend.tests.constants import create_test_app, patched_environment


class FrontendTestCase(unittest.TestCase):
    """Base case wiring a frontend test client to a mocked environment"""

    environment = None
    public_key = None

    def setUp(self):
        """Build the app with its environment, key file and metadata mocked"""
        environment = patched_environment(self.environment)
        environment.start()
        self.addCleanup(environment.stop)
        self.app = create_test_app(self.public_key)
        self.test_app = self.app.test_client()

    def set_token_cookie(self, token):
        """Send the given token as the frontend's auth cookie"""
        self.test_app.set_cookie(self.app.config['TOKEN_NAME'], token)

    def app_function(self, name):
        """Look up a helper defined inside create_app() by name.

        The frontend defines its helpers as closures over create_app(), so they
        are only reachable through the closure of a registered view function.
        """
        for view in self.app.view_functions.values():
            variables = dict(zip(view.__code__.co_freevars,
                                 view.__closure__ or ()))
            if name in variables:
                return variables[name].cell_contents
        raise AssertionError(f'{name} is not defined in create_app()')
