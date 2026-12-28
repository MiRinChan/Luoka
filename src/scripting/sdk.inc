R"py(
import json
import _luoka_host as _host

def _validate_numbers(v):
    if isinstance(v, float):
        if v != v or v == float('inf') or v == float('-inf'):
            raise ValueError('Non-finite JSON number')
    elif isinstance(v, dict):
        for item in v.values():
            _validate_numbers(item)
    elif isinstance(v, list) or isinstance(v, tuple):
        for item in v:
            _validate_numbers(item)

def rpc(method, payload):
    _validate_numbers(payload)
    response = _host.decode_json(_host.call(method, json.dumps(payload)))
    if not isinstance(response, dict) or type(response.get('ok')) is not bool:
        raise RuntimeError('Invalid RPC response')
    if not response['ok']:
        raise RuntimeError(str(response.get('error', 'RPC failed')))
    return response.get('result')

def wrap(value):
    if isinstance(value, dict) and 'handle' in value:
        return RemoteHandle(value['handle'])
    return value

class RemoteHandle:
    def __init__(self, handle):
        self.handle = handle
    def call(self, method, *args):
        values = []
        for arg in args:
            if isinstance(arg, RemoteHandle):
                arg = {'handle':arg.handle}
            values.append(arg)
        return wrap(rpc('java.invoke', {'handle':self.handle,'method':method,'args':values}))
    def field(self, name):
        return wrap(rpc('java.field', {'handle':self.handle,'name':name}))
    def release(self):
        return rpc('java.release', {'handle':self.handle})
    def __getattr__(self, name):
        def invoke(*args):
            return self.call(name, *args)
        return invoke

import inspect

class UiEvent:
    def __init__(self, type, id='', value=None):
        self.type = type
        self.id = id
        self.value = value
    def __bool__(self):
        return self.type not in ('timeout', 'close')

class Session:
    def __init__(self):
        self._closed = False
        self._callbacks = {}
    def running(self):
        return not self._closed and not _host.is_cancelled()
    def close(self):
        self._closed = True
    def _serialize(self, nodes, callbacks):
        result = []
        for node in nodes:
            clean = {}
            for key, value in node.items():
                if key in ('on_click', 'on_change', 'on_submit'):
                    if callable(value):
                        callbacks[(node['id'], key[3:])] = value
                elif key == 'children':
                    clean[key] = self._serialize(value, callbacks)
                else:
                    clean[key] = value
            result.append(clean)
        return result
    def render(self, nodes, title=None):
        callbacks = {}
        payload = {'nodes':self._serialize(nodes, callbacks)}
        if title is not None:
            payload['title'] = str(title)
        result = rpc('ui.render', payload)
        self._callbacks = callbacks
        return result
    def wait_event(self, timeout=None):
        if self._closed:
            return UiEvent('close')
        data = rpc('ui.wait_event', {'timeout':timeout})
        ev = UiEvent(data['type'], data.get('id', ''), data.get('value'))
        if ev.type == 'close':
            self.close()
        callback = self._callbacks.get((ev.id, ev.type))
        if callable(callback):
            try:
                signature = inspect.signature(callback)
            except Exception:
                signature = inspect.signature(callback.__call__)
            p = inspect.Parameter
            positional = (p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD, p.VAR_POSITIONAL)
            params = [arg for arg in signature.parameters.values() if arg.kind in positional]
            if params and (ev.type != 'click' or params[0].default is inspect.Parameter.empty):
                callback(ev.value)
            else:
                callback()
        return ev
    def loop(self, builder, timeout=None, title=None):
        while self.running():
            self.render(builder(), title=title)
            self.wait_event(timeout)

class UI:
    Session = Session
    UiEvent = UiEvent
    def Card(self, children):
        return {'type':'Card', 'children':children}
    def CardHeader(self, title, icon=None):
        return {'type':'CardHeader', 'title':title, 'icon':icon}
    def Banner(self, title, subtitle='', icon=None):
        return {'type':'Banner', 'title':title, 'subtitle':subtitle, 'icon':icon}
    def StatusBanner(self, text, is_error=False, title=''):
        return {'type':'StatusBanner', 'text':text, 'is_error':bool(is_error), 'title':title}
    def CodeBlock(self, text):
        return {'type':'CodeBlock', 'text':text}
    def CopyButton(self, id, label, text, on_click=None):
        return {'type':'CopyButton', 'id':id, 'label':label, 'text':text, 'on_click':on_click}
    def Image(self, src, caption='', height_dp=160):
        return {'type':'Image', 'src':src, 'caption':caption, 'height_dp':height_dp}
    def Section(self, title):
        return {'type':'Section', 'title':title}
    def Text(self, text, style='body', mono=False):
        return {'type':'Text', 'text':text, 'style':style, 'mono':mono}
    def Switch(self, id, title, checked=False, subtitle='', enabled=True, on_change=None):
        return {'type':'Switch', 'id':id, 'title':title, 'checked':checked, 'subtitle':subtitle, 'enabled':enabled, 'on_change':on_change}
    def Button(self, id, label, primary=False, destructive=False, enabled=True, icon=None, on_click=None):
        return {'type':'Button', 'id':id, 'label':label, 'primary':primary, 'destructive':destructive, 'enabled':enabled, 'icon':icon, 'on_click':on_click}
    def Row(self, children):
        return {'type':'Row', 'children':children}
    def ListItem(self, id, title, subtitle='', trailing='', clickable=False, on_click=None):
        clickable = clickable or callable(on_click)
        return {'type':'ListItem', 'id':id, 'title':title, 'subtitle':subtitle, 'trailing':trailing, 'clickable':clickable, 'on_click':on_click}
    def Link(self, label, url):
        return {'type':'Link', 'label':label, 'url':url}
    def Input(self, id, label, value='', placeholder='', submit_label=None, on_change=None, on_submit=None):
        return {'type':'Input', 'id':id, 'label':label, 'value':value, 'placeholder':placeholder, 'submit_label':submit_label, 'on_change':on_change, 'on_submit':on_submit}
    def Divider(self):
        return {'type':'Divider'}
    def Output(self, lines):
        if isinstance(lines, str):
            lines = [lines]
        return {'type':'Output', 'lines':lines}
ui = UI()

class Log:
    def info(self, msg):
        return rpc('log.info', {'message': str(msg)})
    def warn(self, msg):
        return rpc('log.warn', {'message': str(msg)})
    def error(self, msg):
        return rpc('log.error', {'message': str(msg)})
    def notify(self, msg):
        return rpc('log.notify', {'message': str(msg)})
log = Log()

class Host:
    def locale(self):
        return rpc('host.locale', {})
host = Host()

class Clipboard:
    def set(self, text):
        return rpc('clipboard.set', {'text': str(text)})
clipboard = Clipboard()

class Files:
    def export_dir(self, files):
        return rpc('files.export_dir', {'files': files})
    def share_zip(self, archive_name, files, title=''):
        return rpc('files.share_zip', {'archive_name': str(archive_name), 'files': files, 'title': str(title)})
files = Files()

class Shell:
    def run(self, cmd, timeout_ms=10000):
        return rpc('shell.run', {'cmd': cmd, 'timeout_ms': timeout_ms})
shell = Shell()

class Settings:
    def get(self, namespace, key):
        return rpc('settings.get', {'namespace': namespace, 'key': key})
    def put(self, namespace, key, value):
        return rpc('settings.put', {'namespace': namespace, 'key': key, 'value': str(value)})
settings = Settings()

class Storage:
    def get(self, key, default=None):
        return rpc('storage.get', {'key': key, 'default': default})
    def set(self, key, value):
        return rpc('storage.set', {'key': key, 'value': value})
    def delete(self, key):
        return rpc('storage.delete', {'key': key})
storage = Storage()

class Http:
    def request(self, method, url, headers=None, body=None, timeout_ms=10000):
        return rpc('http.request', {'method': method, 'url': url, 'headers': headers, 'body': body, 'timeout_ms': timeout_ms})
    def get(self, url, headers=None, timeout_ms=10000):
        return self.request('GET', url, headers, None, timeout_ms)
    def post(self, url, body=None, headers=None, timeout_ms=10000):
        return self.request('POST', url, headers, body, timeout_ms)
http = Http()

class Radio:
    def default_data_sub_id(self):
        return rpc('radio.default_data_sub_id', {})
    def active_sub_ids(self):
        return rpc('radio.active_sub_ids', {})
    def override_carrier_config(self, sub_id, overrides, persistent=False):
        return rpc('radio.override_carrier_config', {'sub_id': sub_id, 'overrides': overrides, 'persistent': persistent})
    def reset_carrier_config(self, sub_id):
        return rpc('radio.reset_carrier_config', {'sub_id': sub_id})
radio = Radio()

class Input:
    def tap(self, x, y):
        return rpc('input.tap', {'x': x, 'y': y})
    def swipe(self, x1, y1, x2, y2, duration_ms=300):
        return rpc('input.swipe', {'x1': x1, 'y1': y1, 'x2': x2, 'y2': y2, 'duration_ms': duration_ms})
    def text(self, value):
        return rpc('input.text', {'value': value})
    def key(self, keycode):
        return rpc('input.key', {'keycode': keycode})
    def dump_ui(self):
        return rpc('input.dump_ui', {})
input = Input()

class Binder:
    def service(self, name):
        return wrap(rpc('binder.service', {'name': name}))
binder = Binder()

class Java:
    def class_(self, name):
        return wrap(rpc('java.class', {'name': name}))
java = Java()
)py"
