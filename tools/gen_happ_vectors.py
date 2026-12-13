#!/usr/bin/env python3
"""Generate synthetic Happ test vectors (dev-only, never shipped in the app).

Uses the Python reference algorithm from decrypt_happ.py as the source of truth and
inverse-constructs synthetic `happ://crypt5/<payload>` links plus AES-128-GCM known-answer
vectors. No real subscription data, UUIDs or provider secrets are used.

The v1 keyring resource is read from core-vpn/src/main/resources/happ/keyring.json and the
public test key key02 is taken from the official Happ documentation.

Run: python3 tools/gen_happ_vectors.py
"""
import base64
import json
import random
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import padding
from cryptography.hazmat.primitives.ciphers.aead import AESGCM, ChaCha20Poly1305

ROOT = Path(__file__).resolve().parents[1]
KEYRING = ROOT / "core-vpn/src/main/resources/happ/keyring.json"
OUT = ROOT / "core-vpn/src/test/resources/happ/vectors"

KEY02 = b'key02:+]%4ij#P"/'  # public temporary test key from Happ dev docs
IV = b"kkkkkkkkkkkk"  # fixed AES-GCM IV from Happ dev docs


def b64(data: bytes) -> str:
    return base64.b64encode(data).decode()


def swap_pairs(data: bytes) -> bytes:
    result = bytearray(data)
    for i in range(0, len(result) - 1, 2):
        result[i], result[i + 1] = result[i + 1], result[i]
    return bytes(result)


def block_pair_swap(data: bytes) -> bytes:
    result = bytearray(data)
    full = len(result) - len(result) % 4
    for i in range(0, full, 4):
        result[i], result[i + 2] = result[i + 2], result[i]
        result[i + 1], result[i + 3] = result[i + 3], result[i + 1]
    return bytes(result)


def random_printable(rng: random.Random, size: int) -> bytes:
    return bytes(rng.randrange(33, 127) for _ in range(size))


def build_crypt5(url: str, salted: bool, rng: random.Random, keyring: dict) -> dict:
    marker = next(iter(keyring["crypt5"]))
    private_key = serialization.load_der_private_key(
        base64.b64decode(keyring["crypt5"][marker]), password=None
    )
    public_key = private_key.public_key()

    chacha_key = bytes(rng.randrange(0, 256) for _ in range(32))
    nonce = random_printable(rng, 12)
    intermediate = swap_pairs(base64.b64encode(url.encode()))
    ciphertext = ChaCha20Poly1305(chacha_key).encrypt(nonce, intermediate, None)
    url_b64 = base64.b64encode(ciphertext)

    if salted:
        salt = bytes(rng.randrange(65, 91) for _ in range(8))
        value = bytes(k ^ salt[i % 8] for i, k in enumerate(chacha_key))
        tag = bytes([rng.randrange(65, 91), rng.randrange(65, 91)])
        prefix = nonce + tag + salt
    else:
        value = chacha_key
        prefix = nonce

    rsa_plain = swap_pairs(base64.b64encode(value))
    rsa_ciphertext = public_key.encrypt(rsa_plain, padding.PKCS1v15())
    rsa_b64 = base64.b64encode(rsa_ciphertext)

    body = prefix + str(len(url_b64)).encode() + b":" + url_b64 + rsa_b64
    swapped = marker[:4].encode() + body + marker[4:].encode()
    payload = block_pair_swap(swapped).decode("ascii")
    return {
        "kind": "crypt5",
        "layout": "salted" if salted else "legacy",
        "marker": marker,
        "payload": payload,
        "link": "happ://crypt5/" + payload,
        "expectedUrl": url,
    }


def build_corrupted_crypt5(url: str, rng: random.Random, keyring: dict) -> dict:
    marker = next(iter(keyring["crypt5"]))
    private_key = serialization.load_der_private_key(
        base64.b64decode(keyring["crypt5"][marker]), password=None
    )
    public_key = private_key.public_key()
    chacha_key = bytes(rng.randrange(0, 256) for _ in range(32))
    nonce = random_printable(rng, 12)
    intermediate = swap_pairs(base64.b64encode(url.encode()))
    ciphertext = ChaCha20Poly1305(chacha_key).encrypt(nonce, intermediate, None)
    url_b64 = base64.b64encode(ciphertext)
    salt = bytes(rng.randrange(65, 91) for _ in range(8))
    value = bytes(k ^ salt[i % 8] for i, k in enumerate(chacha_key))
    tag = bytes([rng.randrange(65, 91), rng.randrange(65, 91)])
    rsa_plain = swap_pairs(base64.b64encode(value))
    rsa_ciphertext = bytearray(public_key.encrypt(rsa_plain, padding.PKCS1v15()))
    rsa_ciphertext[-1] ^= 0x01
    body = nonce + tag + salt + str(len(url_b64)).encode() + b":" + url_b64 + base64.b64encode(
        bytes(rsa_ciphertext)
    )
    swapped = marker[:4].encode() + body + marker[4:].encode()
    return {
        "kind": "crypt5",
        "payload": block_pair_swap(swapped).decode("ascii"),
        "expectedError": "DecryptionFailed",
    }


def build_aes_vector(key_id: str, key: bytes, plaintext: bytes, rng: random.Random) -> dict:
    tag_and_body = AESGCM(key).encrypt(IV, plaintext, None)
    tag, body = tag_and_body[-16:], tag_and_body[:-16]
    tampered_tag = bytearray(tag)
    tampered_tag[0] ^= 0x01
    return {
        "kind": "aesgcm",
        "keyId": key_id,
        "keyB64": b64(key),
        "ivB64": b64(IV),
        "plaintextB64": b64(plaintext),
        "ciphertextB64": b64(body),
        "tagB64": b64(tag),
        "tamperedTagB64": b64(bytes(tampered_tag)),
    }


def vless_outbound(tag: str) -> dict:
    return {
        "tag": tag,
        "protocol": "vless",
        "settings": {
            "vnext": [
                {
                    "address": "203.0.113.10",
                    "port": 443,
                    "users": [
                        {"id": "00000000-0000-0000-0000-000000000000", "encryption": "none"}
                    ],
                }
            ]
        },
        "streamSettings": {
            "network": "tcp",
            "security": "tls",
            "tlsSettings": {"serverName": "server.test"},
        },
    }


def profile(remarks: str) -> dict:
    via_entry = vless_outbound("via-entry")
    via_entry["streamSettings"]["sockopt"] = {"dialerProxy": "ENTRY-IN"}
    return {
        "remarks": remarks,
        "log": {"loglevel": "none"},
        "dns": {
            "queryStrategy": "UseIP",
            "servers": [
                "1.1.1.1",
                "8.8.8.8",
                {"address": "203.0.113.53", "port": 53, "domains": ["domain:local.test"]},
            ],
        },
        "inbounds": [
            {"tag": "MIXED", "protocol": "mixed", "listen": "127.0.0.1", "port": 10808},
            {"tag": "HTTP", "protocol": "http", "listen": "127.0.0.1", "port": 10809},
            {
                "tag": "ENTRY-SOCKS",
                "protocol": "socks",
                "listen": "127.0.0.1",
                "port": 10811,
                "settings": {
                    "udp": False,
                    "users": [{"user": "entry", "pass": "entry-pass"}],
                },
            },
        ],
        "outbounds": [
            vless_outbound("proxy"),
            vless_outbound("ENTRY-1-01"),
            vless_outbound("ENTRY-2-01"),
            via_entry,
            {"tag": "direct", "protocol": "freedom", "settings": {"domainStrategy": "UseIP"}},
            {"tag": "block", "protocol": "blackhole", "settings": {}},
            {
                "tag": "block-http",
                "protocol": "blackhole",
                "settings": {"response": {"type": "http"}},
            },
            {"tag": "LOOP-01", "protocol": "loopback", "settings": {"inboundTag": "01-REROUTE"}},
            {
                "tag": "ENTRY-IN",
                "protocol": "socks",
                "settings": {
                    "servers": [
                        {
                            "address": "127.0.0.1",
                            "port": 10811,
                            "users": [{"user": "entry", "pass": "entry-pass"}],
                        }
                    ]
                },
            },
        ],
        "routing": {
            "domainStrategy": "IPIfNonMatch",
            "balancers": [
                {"tag": "PROXY-BAL", "selector": ["proxy"], "strategy": {"type": "leastPing"}},
                {
                    "tag": "01-FALLBACK",
                    "selector": ["ENTRY-1-"],
                    "strategy": {"type": "leastLoad"},
                },
                {"tag": "02-FALLBACK", "selector": ["ENTRY-2-"], "strategy": {"type": "leastPing"}},
            ],
            "rules": [
                {"type": "field", "ip": ["::/0"], "outboundTag": "block"},
                {"type": "field", "network": "udp", "port": "443", "outboundTag": "block"},
                {"type": "field", "inboundTag": ["ENTRY-SOCKS"], "balancerTag": "01-FALLBACK"},
                {"type": "field", "inboundTag": ["01-REROUTE"], "balancerTag": "02-FALLBACK"},
                {"type": "field", "ip": ["198.51.100.0/24"], "balancerTag": "PROXY-BAL"},
                {
                    "type": "field",
                    "domain": ["domain:provider.test", "domain:api.provider.test"],
                    "balancerTag": "PROXY-BAL",
                },
                {"type": "field", "domain": ["geosite:private"], "outboundTag": "direct"},
                {"type": "field", "ip": ["geoip:private"], "outboundTag": "direct"},
                {
                    "type": "field",
                    "domain": ["geosite:category-ru", "domain:yandex.test"],
                    "outboundTag": "direct",
                },
                {"type": "field", "ip": ["geoip:ru"], "outboundTag": "direct"},
                {"type": "field", "network": "tcp,udp", "balancerTag": "PROXY-BAL"},
            ],
        },
        "burstObservatory": {
            "subjectSelector": ["proxy"],
            "pingConfig": {
                "destination": "https://www.gstatic.com/generate_204",
                "interval": "1m",
                "timeout": "5s",
                "sampling": 3,
            },
        },
    }


def main() -> None:
    keyring = json.loads(KEYRING.read_text())
    OUT.mkdir(parents=True, exist_ok=True)

    url = "https://subscription.invalid/synthetic?key=key11&vector=crypt5"
    for name, salted, seed in (
        ("crypt5_salted.json", True, 101),
        ("crypt5_legacy.json", False, 202),
    ):
        vector = build_crypt5(url, salted, random.Random(seed), keyring)
        (OUT / name).write_text(json.dumps(vector, indent=2) + "\n")

    corrupted = build_corrupted_crypt5(url, random.Random(303), keyring)
    (OUT / "crypt5_corrupted.json").write_text(json.dumps(corrupted, indent=2) + "\n")

    unknown_sh = b"zzzzzzzz" + b"ABCD" * 12
    unknown = {
        "kind": "crypt5",
        "payload": block_pair_swap(unknown_sh).decode("ascii"),
        "expectedError": "UnknownMarker",
    }
    (OUT / "crypt5_unknown_marker.json").write_text(json.dumps(unknown, indent=2) + "\n")

    key11 = base64.b64decode(keyring["aesGcm"]["key11"])
    (OUT / "aesgcm_key02.json").write_text(
        json.dumps(
            build_aes_vector(
                "key02", KEY02, b'{"profiles":[],"vector":"key02-public-test-key"}', random.Random(404)
            ),
            indent=2,
        )
        + "\n"
    )
    (OUT / "aesgcm_key11.json").write_text(
        json.dumps(
            build_aes_vector(
                "key11", key11, b'{"profiles":[],"vector":"key11-reference-key"}', random.Random(505)
            ),
            indent=2,
        )
        + "\n"
    )

    profiles = [profile("Test Germany"), profile("Test USA")]
    (OUT / "subscription_profiles.json").write_text(json.dumps(profiles, indent=2) + "\n")
    (OUT / "subscription_uris.txt").write_text(
        "\n".join(
            [
                "vless://00000000-0000-0000-0000-000000000000@198.51.100.10:443"
                "?encryption=none&security=tls&sni=server.test&type=tcp#Test%20URI%20One",
                "trojan://synthetic-password@198.51.100.11:443?security=tls&sni=server.test"
                "#Test%20URI%20Two",
            ]
        )
        + "\n"
    )
    (OUT / "subscription_decoy_plain.txt").write_text(
        "vless://x@node.example:443#DECOY\n"
        "ОБНОВИТЕ HAPP — доступ ограничен, обратитесь к провайдеру.\n"
    )
    (OUT / "subscription_decoy_base64.txt").write_text(
        b64(
            "559314ea-fake-node@fake.example:443 fake node\nОБНОВИТЕ КЛЮЧ\n".encode()
        )
        + "\n"
    )

    for path in sorted(OUT.iterdir()):
        print(f"{path.name}: {path.stat().st_size} bytes")


if __name__ == "__main__":
    main()
