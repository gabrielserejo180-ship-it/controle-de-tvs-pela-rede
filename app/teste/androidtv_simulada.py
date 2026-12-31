"""Android TV simulada (portas 6466 e 6467) com as mensagens da biblioteca androidtvremote2,
independente do código do app. Uso: androidtv_simulada.py IP ARQUIVO_CODIGO"""
import hashlib, os, socket, sys, threading
import androidtvremote2.polo_pb2 as polo, androidtvremote2.remotemessage_pb2 as rm
from cryptography import x509
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID
import datetime
from OpenSSL import SSL, crypto

ip, arq = sys.argv[1:3]
k = rsa.generate_private_key(65537, 2048)
n = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "atv")])
cert = (x509.CertificateBuilder().subject_name(n).issuer_name(n).public_key(k.public_key()).serial_number(1)
        .not_valid_before(datetime.datetime(2020, 1, 1)).not_valid_after(datetime.datetime(2049, 1, 1)).sign(k, hashes.SHA256()))
pareados = set()
b = lambda v: v.to_bytes((v.bit_length() + 7) // 8, "big")

def ctx(checar):
    c = SSL.Context(SSL.TLS_SERVER_METHOD)
    c.use_privatekey(crypto.PKey.from_cryptography_key(k)); c.use_certificate(crypto.X509.from_cryptography(cert))
    c.set_verify(SSL.VERIFY_PEER | SSL.VERIFY_FAIL_IF_NO_PEER_CERT, lambda con, x, *_: not checar or x.digest("sha256") in pareados)
    c.set_session_cache_mode(SSL.SESS_CACHE_OFF)
    return c

def ler(c, tipo):
    n = s = 0
    while True:
        x = c.recv(1)[0]; n |= (x & 127) << s; s += 7
        if x < 128: break
    d = b""
    while len(d) < n: d += c.recv(n - len(d))
    m = tipo(); m.ParseFromString(d); return m

def mandar(c, m):
    d = m.SerializeToString(); n = len(d); p = b""
    while n > 127: p += bytes([n & 127 | 128]); n >>= 7
    c.sendall(p + bytes([n]) + d)

def novo():
    m = polo.OuterMessage(); m.protocol_version = 2; m.status = 200; return m

def parear(c):
    x = c.get_peer_certificate()
    m = ler(c, polo.OuterMessage); assert m.pairing_request.service_name == "atvremote" and m.protocol_version == 2
    r = novo(); r.pairing_request_ack.server_name = "atv"; mandar(c, r)
    m = ler(c, polo.OuterMessage); assert m.options.input_encodings[0].type == 3 and m.options.preferred_role == 1
    r = novo(); e = r.options.input_encodings.add(); e.type = 3; e.symbol_length = 6; mandar(c, r)
    m = ler(c, polo.OuterMessage); assert m.configuration.encoding.symbol_length == 6 and m.configuration.client_role == 1
    a, s = x.to_cryptography().public_key().public_numbers(), k.public_key().public_numbers()
    nonce = os.urandom(2); h = hashlib.sha256(b(a.n) + b(a.e) + b(s.n) + b(s.e) + nonce).digest()
    open(arq + ".t", "w").write((h[:1] + nonce).hex().upper()); os.replace(arq + ".t", arq)
    r = novo(); r.configuration_ack.SetInParent(); mandar(c, r)
    m = ler(c, polo.OuterMessage); r = novo()
    if m.secret.secret != h: r.status = 402; return mandar(c, r)
    pareados.add(x.digest("sha256")); r.secret_ack.secret = h; mandar(c, r); print("PAREADO", flush=True)

def comandar(c):
    m = rm.RemoteMessage(); m.remote_configure.code1 = 639; m.remote_configure.device_info.model = "BRAVIA 4K"; m.remote_configure.device_info.vendor = "TesteTV"; mandar(c, m)
    r = ler(c, rm.RemoteMessage); assert r.remote_configure.code1 == 611 and r.remote_configure.device_info.package_name == "atvremote"
    m = rm.RemoteMessage(); m.remote_set_active.SetInParent(); mandar(c, m)
    assert ler(c, rm.RemoteMessage).remote_set_active.active == 611
    m = rm.RemoteMessage(); m.remote_start.started = True; mandar(c, m)
    m = rm.RemoteMessage(); m.remote_ping_request.val1 = 300; mandar(c, m)
    while True:
        r = ler(c, rm.RemoteMessage)
        if r.HasField("remote_ping_response"): print("PONG", r.remote_ping_response.val1, flush=True)
        elif r.HasField("remote_key_inject"): print("TECLA", rm.RemoteKeyCode.Name(r.remote_key_inject.key_code), rm.RemoteDirection.Name(r.remote_key_inject.direction), flush=True)
        elif r.HasField("remote_app_link_launch_request"): print("APP", r.remote_app_link_launch_request.app_link, flush=True)

def servir(porta, f, checar):
    s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind((ip, porta)); s.listen()
    def um(x):
        c = SSL.Connection(ctx(checar), x); c.set_accept_state()
        try: c.do_handshake(); f(c)
        except (SSL.Error, IndexError): pass
        finally: x.close()
    while True: threading.Thread(target=um, args=(s.accept()[0],), daemon=True).start()

threading.Thread(target=servir, args=(6467, parear, False), daemon=True).start()
print("PRONTA", flush=True)
servir(6466, comandar, True)
