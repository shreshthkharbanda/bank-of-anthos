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
Example constants and app fixtures used in frontend tests
"""

import datetime
import os
from unittest.mock import MagicMock, mock_open, patch

import jwt
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import rsa

VERSION = '1'
LOCAL_ROUTING = '123456789'
EXTERNAL_ROUTING = '987654321'
ACCOUNT_ID = '1234567890'
OTHER_ACCOUNT_ID = '9876543210'
USERNAME = 'jdoe'
DISPLAY_NAME = 'John Doe'
TIMESTAMP_FORMAT = '%Y-%m-%dT%H:%M:%S.%f%z'
CLUSTER_NAME = 'test-cluster'
POD_ZONE = 'test-zone'

EXAMPLE_ENVIRONMENT = {
    'VERSION': VERSION,
    'TRANSACTIONS_API_ADDR': 'ledgerwriter:8080',
    'USERSERVICE_API_ADDR': 'userservice:8080',
    'BALANCES_API_ADDR': 'balancereader:8080',
    'HISTORY_API_ADDR': 'transactionhistory:8080',
    'CONTACTS_API_ADDR': 'contacts:8080',
    'PUB_KEY_PATH': 'publickey',
    'LOCAL_ROUTING_NUM': LOCAL_ROUTING,
    'ENABLE_TRACING': 'false',
    'CLUSTER_NAME': CLUSTER_NAME,
    'POD_ZONE': POD_ZONE,
    'SCHEME': 'http',
}


def generate_rsa_key():
    """Generate a priv,pub key pair in PEM form for signing test tokens"""
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    private_key = key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.TraditionalOpenSSL,
        encryption_algorithm=serialization.NoEncryption(),
    )
    public_key = key.public_key().public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    return private_key.decode('utf-8'), public_key.decode('utf-8')


EXAMPLE_PRIVATE_KEY, EXAMPLE_PUBLIC_KEY = generate_rsa_key()


def example_token(private_key=None, account_id=ACCOUNT_ID, expired=False,
                  algorithm='RS256'):
    """Sign a token the frontend would accept from userservice"""
    now = datetime.datetime.now(datetime.timezone.utc)
    expiry = now - datetime.timedelta(hours=1) if expired \
        else now + datetime.timedelta(hours=1)
    payload = {
        'user': USERNAME,
        'acct': account_id,
        'name': DISPLAY_NAME,
        'iat': now,
        'exp': expiry,
    }
    key = EXAMPLE_PRIVATE_KEY if private_key is None else private_key
    return jwt.encode(payload, key, algorithm=algorithm)


def example_timestamp(offset_days=0):
    """A ledger timestamp in the format the frontend parses"""
    moment = datetime.datetime.now(datetime.timezone.utc) \
        - datetime.timedelta(days=offset_days)
    return moment.strftime(TIMESTAMP_FORMAT)


def patched_environment(environment=None):
    """Patch in the environment the frontend is deployed with.

    The app reads some values at request time, not only at startup, so this
    stays active for the length of a test rather than just create_app().
    """
    env = dict(EXAMPLE_ENVIRONMENT)
    if environment is not None:
        env.update(environment)
    return patch.dict(os.environ, env, clear=True)


def create_test_app(public_key=None):
    """Build the frontend app with its key file and metadata server mocked.

    create_app() opens the public key from disk and queries the GCE metadata
    server, neither of which exists under test. The environment must already
    be patched, e.g. by patched_environment().
    """
    from frontend.frontend import create_app  # pylint: disable=import-outside-toplevel

    key = EXAMPLE_PUBLIC_KEY if public_key is None else public_key
    unreachable_metadata = MagicMock()
    unreachable_metadata.ok = False
    with patch('frontend.frontend.open', mock_open(read_data=key)), \
            patch('frontend.frontend.requests.get',
                  return_value=unreachable_metadata):
        app = create_app()
    app.config['TESTING'] = True
    return app
