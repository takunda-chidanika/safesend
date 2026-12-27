from typing import Any
from uuid import UUID

import jwt

from app.client.keycloak_keys import KeycloakKeys
from app.domain.caller import Caller
from app.domain.errors import TokenRefused

# Fixed here and never read from the token. Otherwise its sender could choose a weaker check.
ALGORITHM = "RS256"
AUDIENCE = "safesend-api"
# The clocks of Keycloak and this service may differ this much. The Java services allow the same.
CLOCK_SECONDS = 60


class KeycloakTokenChecker:
    def __init__(self, keys: KeycloakKeys, issuer: str) -> None:
        self._keys = keys
        self._issuer = issuer

    async def check(self, token: str) -> Caller:
        try:
            header = jwt.get_unverified_header(token)
            # Before looking for the key, so that such a token never makes us ask Keycloak.
            if header.get("alg") != ALGORITHM or "kid" not in header:
                raise TokenRefused
            key = await self._keys.find(header["kid"])
            if key is None:
                raise TokenRefused
            # PyJWT checks the signature, and the times that the token has. The rest it checks only when asked.
            claims = jwt.decode(
                token, key, algorithms=[ALGORITHM], audience=AUDIENCE, issuer=self._issuer, leeway=CLOCK_SECONDS,
                options={"require": ["exp", "iss", "aud", "sub"], "enforce_minimum_key_length": True})
        except jwt.PyJWTError as error:
            raise TokenRefused from error
        return Caller(_user_id(claims["sub"]), _roles(claims))


def _user_id(subject: str) -> UUID:
    """Python also reads capitals, braces and other forms. One user must have only one spelling."""
    try:
        user_id = UUID(subject)
    except ValueError as error:
        raise TokenRefused from error
    if str(user_id) != subject:
        raise TokenRefused
    return user_id


def _roles(claims: dict[str, Any]) -> frozenset[str]:
    """Keycloak puts them in realm_access.roles. Anything with another shape gives no role."""
    match claims:
        case {"realm_access": {"roles": [*roles]}}:
            return frozenset(role for role in roles if isinstance(role, str))
    return frozenset()
