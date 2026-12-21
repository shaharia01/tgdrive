"""
Telegram storage backend for TgDrive. Runs inside the Android app through Chaquopy.

How storage maps onto Telegram
  * ONE private forum supergroup ("TgDrive Storage") holds everything. It is archived and muted so it
    stays out of your main chat list, but you can still open it in Telegram and browse topics there.
  * Every folder is a forum topic. The topic title is the folder path ("Photos/2026/Trip"), so nested
    folders are simply topics whose titles contain "/".
  * Topic id 1 is the group's built-in "General" topic; it is the root folder.
  * Files are always sent as documents (force_file=True), never as compressed photos or videos.

Threading: Telethon is asyncio based. One event loop lives in a daemon thread and every public
function below blocks the calling thread until its coroutine has finished, so Kotlin can call these
from any background thread.
"""
import asyncio
import datetime
import json
import logging
import os
import threading

from telethon import TelegramClient, errors, functions, types
from telethon.sessions import StringSession

STORAGE_TITLE = "TgDrive Storage"
STORAGE_ABOUT = "Private storage for the TgDrive app. Every topic is a folder."
GENERAL_TOPIC = 1
MAX_TOPIC_TITLE = 128
PAGE = 100

log = logging.getLogger("tgbackend")

_loop = None
_loop_lock = threading.Lock()
_client = None
_peer = None
_login = {}


class Cancelled(Exception):
    """Raised from a progress callback to abort a transfer."""


# --------------------------------------------------------------------------- plumbing

def _get_loop():
    global _loop
    with _loop_lock:
        if _loop is None:
            loop = asyncio.new_event_loop()
            threading.Thread(target=loop.run_forever, name="tg-loop", daemon=True).start()
            _loop = loop
        return _loop


def _run(coro):
    """Run a coroutine on the Telegram loop and wait. Errors keep their class name, which the app maps to friendly text."""
    try:
        return asyncio.run_coroutine_threadsafe(coro, _get_loop()).result()
    except Exception as e:
        raise RuntimeError("%s: %s" % (type(e).__name__, e)) from None


def _rand_id():
    return int.from_bytes(os.urandom(8), "big", signed=True)


def _make_cb(listener):
    """Wrap a Kotlin ProgressListener. It returns False when the transfer should stop."""
    if listener is None:
        return None

    def cb(done, total):
        if not listener.onProgress(int(done), int(total)):
            raise Cancelled()

    return cb


def version():
    import telethon
    return telethon.__version__


# --------------------------------------------------------------------------- login

def init(api_id, api_hash, session_string):
    """Create the client and connect. Returns 'authorized' or 'unauthorized'."""
    return _run(_init(int(api_id), str(api_hash), session_string or ""))


async def _init(api_id, api_hash, session_string):
    global _client
    if _client is not None:
        try:
            await _client.disconnect()
        except Exception:
            pass
    _client = TelegramClient(
        StringSession(session_string), api_id, api_hash,
        device_model="Android", system_version="Android", app_version="TgDrive 1.0",
        receive_updates=False,          # a storage app has no use for the update stream
        flood_sleep_threshold=600,      # quietly ride out short FloodWait penalties
        request_retries=5, connection_retries=5, retry_delay=2, auto_reconnect=True,
    )
    await _client.connect()
    return "authorized" if await _client.is_user_authorized() else "unauthorized"


def send_code(phone):
    _run(_send_code(str(phone).strip()))
    return "sent"


async def _send_code(phone):
    await _client.send_code_request(phone)
    _login["phone"] = phone


def sign_in_code(code):
    """Returns 'ok', or 'password_needed' when the account has two-step verification."""
    return _run(_sign_in_code(str(code).strip()))


async def _sign_in_code(code):
    try:
        await _client.sign_in(_login["phone"], code)
    except errors.SessionPasswordNeededError:
        return "password_needed"
    return "ok"


def sign_in_password(password):
    _run(_client.sign_in(password=str(password)))
    return "ok"


def session_string():
    return _client.session.save()


def me():
    return _run(_me())


async def _me():
    u = await _client.get_me()
    name = " ".join(p for p in (u.first_name, u.last_name) if p) or "Telegram user"
    return name + (" (@%s)" % u.username if u.username else "")


def logout():
    global _client, _peer
    try:
        if _client is not None:
            _run(_client.log_out())
    finally:
        _client = None
        _peer = None
        _login.clear()
    return "ok"


# --------------------------------------------------------------------------- storage group

def ensure_storage():
    """Find or create the private forum supergroup. Returns JSON {"id": ..., "hash": ...}."""
    return json.dumps(_run(_ensure_storage()))


def set_storage(channel_id, access_hash):
    global _peer
    _peer = types.InputPeerChannel(int(channel_id), int(access_hash))


async def _find_storage():
    async for d in _client.iter_dialogs():          # includes archived chats
        e = d.entity
        if (isinstance(e, types.Channel) and e.megagroup and getattr(e, "forum", False)
                and getattr(e, "creator", False) and e.title == STORAGE_TITLE):
            return e
    return None


async def _ensure_storage():
    global _peer
    chat = await _find_storage()
    created = False
    if chat is None:
        res = await _client(functions.channels.CreateChannelRequest(
            title=STORAGE_TITLE, about=STORAGE_ABOUT, megagroup=True, forum=True))
        chat = next(c for c in res.chats if isinstance(c, types.Channel))
        created = True
        if not getattr(chat, "forum", False):
            await _client(functions.channels.ToggleForumRequest(
                channel=types.InputChannel(chat.id, chat.access_hash), enabled=True, tabs=False))
    _peer = types.InputPeerChannel(chat.id, chat.access_hash)
    if created:
        await _tidy_chat_list()
    return {"id": chat.id, "hash": chat.access_hash}


async def _tidy_chat_list():
    """Best effort: archive and mute the group so it never clutters the main chat list."""
    try:
        await _client.edit_folder(_peer, 1)
    except Exception as e:  # not fatal
        log.warning("could not archive storage group: %s", e)
    try:
        until = datetime.datetime(2037, 12, 31, tzinfo=datetime.timezone.utc)
        await _client(functions.account.UpdateNotifySettingsRequest(
            peer=types.InputNotifyPeer(_peer),
            settings=types.InputPeerNotifySettings(mute_until=until)))
    except Exception as e:  # not fatal
        log.warning("could not mute storage group: %s", e)


# --------------------------------------------------------------------------- folders (topics)

def list_topics():
    return json.dumps(_run(_list_topics()))


async def _list_topics():
    out, seen = [], set()
    offset_date, offset_id, offset_topic = None, 0, 0
    while True:
        res = await _client(functions.messages.GetForumTopicsRequest(
            peer=_peer, offset_date=offset_date, offset_id=offset_id,
            offset_topic=offset_topic, limit=PAGE))
        topics = list(res.topics)
        if not topics:
            break
        fresh = 0
        for t in topics:
            if isinstance(t, types.ForumTopic) and t.id not in seen:
                seen.add(t.id)
                fresh += 1
                if t.id != GENERAL_TOPIC:
                    out.append({"id": t.id, "title": t.title})
        if len(topics) < PAGE or fresh == 0:
            break
        last = topics[-1]
        by_id = {m.id: m for m in res.messages}
        last_msg = by_id.get(getattr(last, "top_message", 0))
        offset_date = getattr(last_msg, "date", None)
        offset_id = getattr(last, "top_message", 0)
        offset_topic = getattr(last, "id", 0)
    return out


def create_topic(title):
    return _run(_create_topic(str(title)))


async def _create_topic(title):
    res = await _client(functions.messages.CreateForumTopicRequest(
        peer=_peer, title=title[:MAX_TOPIC_TITLE], random_id=_rand_id()))
    for u in getattr(res, "updates", []):
        msg = getattr(u, "message", None)
        if isinstance(msg, types.MessageService) and isinstance(msg.action, types.MessageActionTopicCreate):
            return msg.id
    raise RuntimeError("Telegram did not report the id of the new topic")


def rename_topic(topic_id, title):
    _run(_client(functions.messages.EditForumTopicRequest(
        peer=_peer, topic_id=int(topic_id), title=str(title)[:MAX_TOPIC_TITLE])))
    return "ok"


def delete_topic(topic_id):
    return _run(_delete_topic(int(topic_id)))


async def _delete_topic(topic_id):
    for _ in range(1000):                    # Telegram deletes in batches until offset is 0
        r = await _client(functions.messages.DeleteTopicHistoryRequest(peer=_peer, top_msg_id=topic_id))
        if not getattr(r, "offset", 0):
            break
    return "ok"


# --------------------------------------------------------------------------- file index

def _topic_of(m):
    r = getattr(m, "reply_to", None)
    if r is not None and getattr(r, "forum_topic", False):
        return r.reply_to_top_id or r.reply_to_msg_id or GENERAL_TOPIC
    return GENERAL_TOPIC


def sync_messages(since_id):
    """
    Index every file message newer than since_id.
    Returns JSON {"max_id": <highest message id seen>, "files": [...]}.
    """
    return json.dumps(_run(_sync(int(since_id))))


async def _sync(since_id):
    files, max_id = [], since_id
    async for m in _client.iter_messages(_peer, min_id=since_id, limit=None, wait_time=0.4):
        if m.id > max_id:
            max_id = m.id
        f = m.file
        if f is None:
            continue
        files.append({
            "id": m.id,
            "topic": _topic_of(m),
            "name": f.name or ("file_%d%s" % (m.id, f.ext or "")),
            "size": int(f.size or 0),
            "mime": f.mime_type or "application/octet-stream",
            "date": int(m.date.timestamp() * 1000),
        })
    return {"max_id": max_id, "files": files}


# --------------------------------------------------------------------------- transfers

class _Source:
    """Minimal file-like wrapper that gives Telethon a real string name to work with."""

    def __init__(self, f, name):
        self._f = f
        self.name = name

    def read(self, n=-1):
        return self._f.read(n)

    def seekable(self):
        return self._f.seekable()


def upload(fd, name, size, mime, topic_id, listener):
    """
    Upload the file behind the open file descriptor `fd` as an uncompressed document into the topic.
    Returns the new message id, -1 if cancelled, or -2 if the descriptor is not seekable
    (the caller should then copy the data to a normal file and retry).
    Python takes ownership of fd and closes it.
    """
    return _run(_upload(int(fd), str(name), int(size), mime, int(topic_id), listener))


async def _upload(fd, name, size, mime, topic_id, listener):
    f = os.fdopen(fd, "rb")
    try:
        if not f.seekable():
            return -2
        if size <= 0:
            size = os.fstat(f.fileno()).st_size
        if size <= 0:
            raise ValueError("The file is empty")
        handle = await _client.upload_file(
            _Source(f, name), file_size=size, file_name=name, progress_callback=_make_cb(listener))
        media = types.InputMediaUploadedDocument(
            file=handle,
            mime_type=mime or "application/octet-stream",
            attributes=[types.DocumentAttributeFilename(file_name=name)],
            force_file=True,                 # "send as file": no compression, no photo/video processing
        )
        reply_to = None if topic_id == GENERAL_TOPIC else topic_id
        msg = await _client.send_file(_peer, media, reply_to=reply_to)
        return msg.id
    except Cancelled:
        return -1
    finally:
        f.close()


def download(msg_id, fd, listener):
    """Download the file of message msg_id into the open descriptor fd. Returns False if cancelled."""
    return _run(_download(int(msg_id), int(fd), listener))


async def _download(msg_id, fd, listener):
    f = os.fdopen(fd, "wb")
    try:
        msg = await _client.get_messages(_peer, ids=msg_id)
        if msg is None or msg.file is None:
            raise FileNotFoundError("That file no longer exists in Telegram")
        await _client.download_media(msg, file=f, progress_callback=_make_cb(listener))
        f.flush()
        return True
    except Cancelled:
        return False
    finally:
        f.close()


def delete_messages(ids):
    """ids: JSON list of message ids."""
    id_list = [int(i) for i in json.loads(ids)]
    if id_list:
        _run(_client.delete_messages(_peer, id_list))
    return "ok"


def thumb(msg_id, path):
    """Save the preview thumbnail of a file message to `path` (a .jpg). Returns False if it has none."""
    return _run(_thumb(int(msg_id), str(path)))


async def _thumb(msg_id, path):
    msg = await _client.get_messages(_peer, ids=msg_id)
    if msg is None or msg.file is None:
        return False
    out = await _client.download_media(msg, file=path, thumb=-1)   # -1 = the largest thumbnail
    return bool(out)
