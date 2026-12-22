import secrets
import unittest
from aiohttp import web
from aiohttp.test_utils import TestClient, TestServer
from idea_bridge import create_app


class BridgeTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.token = secrets.token_urlsafe(40)
        self.host = {'Host': 'inbox.test'}
        self.headers = {**self.host, 'Authorization': 'Bearer ' + self.token}

        async def upstream(req):
            self.assertEqual(req.headers['Authorization'], self.headers['Authorization'])
            if req.path.endswith('/audio'):
                return web.Response(body=b'audio', content_type='audio/mp4')
            return web.json_response([req.method, req.raw_path, await req.text()])

        app = web.Application()
        app.router.add_route('*', '/{all:.*}', upstream)
        server = TestServer(app)
        await server.start_server()
        self.addAsyncCleanup(server.close)
        self.client = TestClient(TestServer(create_app('inbox.test', self.token, str(server.make_url('/')).rstrip('/'))))
        await self.client.start_server()
        self.addAsyncCleanup(self.client.close)

    async def test_auth_and_scope(self):
        for method in ('GET','PUT','POST'):
            response = await self.client.request(method, '/v1/ideas', headers=self.host)
            self.assertEqual(response.status, 401)
        self.assertEqual((await self.client.get('/private', headers=self.headers)).status, 404)
        self.assertEqual((await self.client.get('/v1/status')).status, 404)

    async def test_server_owns_routes(self):
        for method, path, body in [('GET','/v1/ideas?limit=200',''), ('POST','/v1/cards/id/answer','{"answer":"yes"}'),
                                   ('PUT','/v1/ideas/id','note'), ('PATCH','/v1/future-feature','data')]:
            response = await self.client.request(method, path, data=body, headers=self.headers)
            self.assertEqual(await response.json(), [method, path, body])
            self.assertIn('no-store', response.headers['Cache-Control'])
        audio = await self.client.get('/v1/ideas/id/audio', headers=self.headers)
        self.assertEqual(audio.content_type, 'audio/mp4')
        self.assertEqual(await audio.read(), b'audio')
