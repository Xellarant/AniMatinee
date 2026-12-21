"""Compare ordinary DNS, verified TLS and public catalog GETs without recording bodies."""

import json
import os
from pathlib import Path
import shutil
import socket
import ssl
import subprocess
import urllib.error
import urllib.request


CATALOG_UA = "AniMatinee-AniWave/1.0 (CloudStream)"
ENDPOINTS = {
    "aniwave.cx": "https://aniwave.cx/api-proxy/info/21?source=anilist",
    "aniwave.bz": "https://aniwave.bz/api-proxy/info/21?source=anilist",
}


def error_info(error):
    result = {"error_type": type(error).__name__}
    if isinstance(error, OSError) and error.errno is not None:
        result["errno"] = error.errno
    if isinstance(error, ssl.SSLCertVerificationError):
        result["verify_code"] = error.verify_code
    return result


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def probe(host, url, has_http2):
    result = {"host": host}
    hosts_file = Path(os.environ.get("SystemRoot", "C:/Windows")) / "System32/drivers/etc/hosts" if os.name == "nt" else Path("/etc/hosts")
    result["hosts_entries"] = [line.split("#", 1)[0].split()[0] for line in hosts_file.read_text().splitlines()
                               if host in line.split("#", 1)[0].split()[1:]] if hosts_file.exists() else []
    if shutil.which("dig"):
        result["dns_queries"] = {}
        for label, resolver in (("system", []), ("cloudflare", ["@1.1.1.1"]), ("google", ["@8.8.8.8"])):
            query = subprocess.run(["dig", "+short", "+time=2", "+tries=1", *resolver, host, "A"],
                                   capture_output=True, text=True, timeout=5)
            result["dns_queries"][label] = {"exit": query.returncode, "answers": query.stdout.splitlines()}
    try:
        addresses = socket.getaddrinfo(host, 443, type=socket.SOCK_STREAM)
        result["dns"] = sorted({address[4][0] for address in addresses})
    except OSError as error:
        result["dns"] = error_info(error)
        addresses = []
    result["tls"] = []
    for family in (socket.AF_INET, socket.AF_INET6):
        address = next((entry for entry in addresses if entry[0] == family), None)
        if address is None:
            continue
        entry = {"family": "IPv4" if family == socket.AF_INET else "IPv6"}
        try:
            context = ssl.create_default_context()
            context.set_alpn_protocols(["http/1.1"])
            with socket.socket(family, socket.SOCK_STREAM) as connection:
                connection.settimeout(10)
                connection.connect(address[4])
                with context.wrap_socket(connection, server_hostname=host) as secure:
                    entry.update(verified=True, version=secure.version(), alpn=secure.selected_alpn_protocol())
        except OSError as error:
            entry.update(error_info(error))
        result["tls"].append(entry)
    try:
        opener = urllib.request.build_opener(NoRedirect)
        request = urllib.request.Request(url, headers={"User-Agent": CATALOG_UA})
        with opener.open(request, timeout=20) as response:
            response.read(1024)
            result["python_http"] = {"status": response.status, "content_type": response.headers.get("Content-Type")}
    except urllib.error.HTTPError as error:
        result["python_http"] = {"status": error.code, "server": error.headers.get("Server"), "cf_mitigated": error.headers.get("cf-mitigated")}
        error.close()
    except (OSError, urllib.error.URLError) as error:
        result["python_http"] = error_info(error.reason if isinstance(error, urllib.error.URLError) and isinstance(error.reason, OSError) else error)
    result["curl"] = []
    modes = [("auto", []), ("IPv4 HTTP/1.1", ["--ipv4", "--http1.1"]), ("IPv6 HTTP/1.1", ["--ipv6", "--http1.1"])]
    if has_http2:
        modes.append(("IPv4 HTTP/2", ["--ipv4", "--http2"]))
    for label, options in modes:
        response = subprocess.run([
            "curl", "--silent", "--output", "NUL" if os.name == "nt" else "/dev/null",
            "--connect-timeout", "10", "--max-time", "20", "--user-agent", CATALOG_UA,
            "--write-out", "%{http_code} %{http_version} %{ssl_verify_result} %{remote_ip}", *options, url,
        ], capture_output=True, text=True, timeout=25)
        fields = response.stdout.split()
        result["curl"].append({"mode": label, "exit": response.returncode, "status": fields[0] if fields else None,
                               "http_version": fields[1] if len(fields) > 1 else None,
                               "tls_verify": fields[2] if len(fields) > 2 else None,
                               "remote_ip": fields[3] if len(fields) > 3 else None})
    return result


if __name__ == "__main__":
    version = subprocess.run(["curl", "--version"], capture_output=True, text=True, check=True).stdout
    print(json.dumps([probe(host, url, "HTTP2" in version) for host, url in ENDPOINTS.items()], indent=2))
