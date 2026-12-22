"""Authenticated tunnel transport. Only idea_ingest owns endpoint dispatch."""
import asyncio
import hmac
import os
import time
from collections import deque

from aiohttp import ClientError, ClientSession, ClientTimeout, web
from yarl import URL

LIMIT = 10 * 1024 * 1024


def create_app(host, token, origin='http://127.0.0.1:8787'):
    if len(token) < 32 or not host:
        raise ValueError('Missing bridge configuration')
    expected = ('Bearer ' + token).encode()
    slots = asyncio.Semaphore(3)
    requests = deque()

    async def forward(req):
        if req.host.split(':')[0].lower() != host or not req.raw_path.startswith('/v1/'):
            raise web.HTTPNotFound()
        auth = req.headers.getall('Authorization', [])
        if len(auth) != 1 or not hmac.compare_digest(auth[0].encode(errors='replace'), expected):
            raise web.HTTPUnauthorized()
        if req.method in ('CONNECT', 'TRACE'):
            raise web.HTTPMethodNotAllowed(req.method, [])
        if 'Content-Encoding' in req.headers:
            raise web.HTTPUnsupportedMediaType()
        if (req.content_length or 0) > LIMIT:
            raise web.HTTPRequestEntityTooLarge(max_size=LIMIT, actual_size=req.content_length)
        now = time.monotonic()
        while requests and requests[0] <= now - 60:
            requests.popleft()
        if slots.locked() or len(requests) >= 30:
            raise web.HTTPTooManyRequests(headers={'Retry-After': '10'})
        requests.append(now)
        headers = {k: v for k, v in req.headers.items()
                   if k.lower() in ('authorization', 'content-type', 'accept', 'range')
                   or k.lower().startswith('x-idea-') or k.lower() == 'x-captured-at'}
        async with slots:
            try:
                body = await asyncio.wait_for(req.read(), 40)
                url = URL(origin + req.raw_path, encoded=True)
                async with ClientSession(timeout=ClientTimeout(total=30)) as client:
                    async with client.request(req.method, url, data=body or None,
                                              headers=headers, allow_redirects=False) as result:
                        out = {k: v for k, v in result.headers.items() if k.lower() in (
                            'content-type', 'content-disposition', 'content-range', 'accept-ranges')}
                        out.update({'Cache-Control': 'private, no-store', 'X-Content-Type-Options': 'nosniff'})
                        return web.Response(status=result.status, body=await result.read(), headers=out)
            except asyncio.TimeoutError:
                raise web.HTTPGatewayTimeout() from None
            except ClientError:
                raise web.HTTPBadGateway() from None

    app = web.Application(client_max_size=LIMIT, handler_args={'auto_decompress': False})
    app.router.add_route('*', '/{rest:.*}', forward)
    return app


if __name__ == '__main__':
    app = create_app(os.environ['IDEA_HOST'], os.environ.pop('IDEA_UPLOAD_TOKEN'))
    web.run_app(app, host=os.environ['IDEA_BRIDGE_IP'], port=8787, access_log=None, keepalive_timeout=15)
