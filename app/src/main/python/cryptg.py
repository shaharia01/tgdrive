"""
Drop-in stand-in for the native `cryptg` package.

Telethon does `import cryptg` and, if it finds it, uses cryptg.encrypt_ige / decrypt_ige for every
MTProto message. Without it Telethon falls back to pure-Python AES, which is far too slow for file
transfers on a phone. This module forwards to com.tgdrive.app.IgeCipher (Java, hardware-accelerated).
"""
from java import jarray, jbyte, jclass

_IGE = jclass("com.tgdrive.app.IgeCipher")


def _to_java(data):
    # Explicit conversion (documented to work for any byte sequence); handles Python's unsigned
    # 0..255 to Java's signed byte range.
    return jarray(jbyte)(data)


def _call(method, data, key, iv):
    try:
        # Fast path: Chaquopy converts bytes straight to a byte[] parameter without a Python-level loop.
        result = method(data, key, iv)
    except TypeError:
        result = method(_to_java(data), _to_java(key), _to_java(iv))
    return bytes(result)  # byte[] implements the buffer protocol; signed bytes come back as 0..255


def encrypt_ige(plain_text, key, iv):
    return _call(_IGE.encrypt, plain_text, key, iv)


def decrypt_ige(cipher_text, key, iv):
    return _call(_IGE.decrypt, cipher_text, key, iv)
