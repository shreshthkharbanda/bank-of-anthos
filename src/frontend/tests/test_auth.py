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
Tests for frontend token verification and the pages it gates
"""

import unittest

import jwt

from frontend.tests.base import FrontendTestCase
from frontend.tests.constants import (
    ACCOUNT_ID,
    DISPLAY_NAME,
    USERNAME,
    example_token,
    generate_rsa_key,
)


class TestTokenVerification(FrontendTestCase):
    """Test cases for verifying tokens against the userservice public key"""

    def setUp(self):
        super().setUp()
        self.verify_token = self.app_function('verify_token')
        self.decode_token = self.app_function('decode_token')

    def test_token_signed_by_the_userservice_key_is_accepted(self):
        """test a token signed by the matching private key verifies"""
        self.assertTrue(self.verify_token(example_token()))

    def test_token_signed_by_another_key_is_rejected(self):
        """test a token signed by a key the frontend does not trust"""
        other_private_key, _ = generate_rsa_key()
        forged = example_token(private_key=other_private_key)
        self.assertFalse(self.verify_token(forged))

    def test_expired_token_is_rejected(self):
        """test a token past its expiry"""
        self.assertFalse(self.verify_token(example_token(expired=True)))

    def test_unsigned_token_is_rejected(self):
        """test a token presented with alg=none"""
        unsigned = jwt.encode({'user': USERNAME, 'acct': ACCOUNT_ID},
                              key=None, algorithm='none')
        self.assertFalse(self.verify_token(unsigned))

    def test_missing_token_is_rejected(self):
        """test no token at all"""
        self.assertFalse(self.verify_token(None))

    def test_malformed_token_is_rejected(self):
        """test a token that is not a JWT"""
        self.assertFalse(self.verify_token('not-a-token'))

    def test_decode_token_reads_the_account_claims(self):
        """test the claims the pages read out of a verified token"""
        claims = self.decode_token(example_token())
        self.assertEqual(claims['acct'], ACCOUNT_ID)
        self.assertEqual(claims['user'], USERNAME)
        self.assertEqual(claims['name'], DISPLAY_NAME)


class TestAuthenticatedRouting(FrontendTestCase):
    """Test cases for pages that redirect on authentication status"""

    def test_root_renders_the_login_page_without_a_token(self):
        """test an anonymous visitor is shown the login page"""
        response = self.test_app.get('/')
        self.assertEqual(response.status_code, 200)
        self.assertIn(b'name="username"', response.data)

    def test_root_renders_the_login_page_with_an_invalid_token(self):
        """test a token the frontend cannot verify is not treated as logged in"""
        other_private_key, _ = generate_rsa_key()
        self.set_token_cookie(example_token(private_key=other_private_key))
        response = self.test_app.get('/')
        self.assertEqual(response.status_code, 200)
        self.assertIn(b'name="username"', response.data)

    def test_home_redirects_to_login_without_a_token(self):
        """test the account page is not served to an anonymous visitor"""
        response = self.test_app.get('/home')
        self.assertEqual(response.status_code, 302)
        self.assertIn('/login', response.headers['Location'])

    def test_home_redirects_to_login_with_an_expired_token(self):
        """test the account page is not served on an expired session"""
        self.set_token_cookie(example_token(expired=True))
        response = self.test_app.get('/home')
        self.assertEqual(response.status_code, 302)
        self.assertIn('/login', response.headers['Location'])

    def test_login_page_redirects_home_when_already_authenticated(self):
        """test a logged in user is not shown the login form again"""
        self.set_token_cookie(example_token())
        response = self.test_app.get('/login')
        self.assertEqual(response.status_code, 302)
        self.assertIn('/home', response.headers['Location'])

    def test_login_page_renders_the_form_without_a_token(self):
        """test the login form is served to an anonymous visitor"""
        response = self.test_app.get('/login')
        self.assertEqual(response.status_code, 200)
        self.assertIn(b'name="password"', response.data)

    def test_signup_page_redirects_home_when_already_authenticated(self):
        """test a logged in user is not shown the signup form"""
        self.set_token_cookie(example_token())
        response = self.test_app.get('/signup')
        self.assertEqual(response.status_code, 302)
        self.assertIn('/home', response.headers['Location'])

    def test_signup_page_renders_the_form_without_a_token(self):
        """test the signup form is served to an anonymous visitor"""
        response = self.test_app.get('/signup')
        self.assertEqual(response.status_code, 200)
        self.assertIn(b'name="username"', response.data)


class TestLogout(FrontendTestCase):
    """Test cases for ending a session"""

    def test_logout_clears_the_session_cookies(self):
        """test logging out deletes the token and consent cookies"""
        self.set_token_cookie(example_token())

        response = self.test_app.post('/logout')

        self.assertEqual(response.status_code, 302)
        self.assertIn('/login', response.headers['Location'])
        cleared = ' '.join(response.headers.getlist('Set-Cookie'))
        self.assertIn(self.app.config['TOKEN_NAME'] + '=;', cleared)
        self.assertIn(self.app.config['CONSENT_COOKIE'] + '=;', cleared)

    def test_logged_out_session_cannot_read_the_account_page(self):
        """test the cleared cookie no longer authenticates"""
        self.set_token_cookie(example_token())
        self.test_app.post('/logout')

        response = self.test_app.get('/home')

        self.assertEqual(response.status_code, 302)
        self.assertIn('/login', response.headers['Location'])


if __name__ == '__main__':
    unittest.main()
