import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  output: "standalone",
  experimental: {
    // The resolver photo archive can be up to 512 MB. Next clones rewrite
    // bodies, and its default 10 MB limit silently truncates larger uploads.
    proxyClientMaxBodySize: "513mb",
    proxyTimeout: 600_000,
  },
  async headers() {
    return [
      {
        source: "/admin/:path*",
        headers: [
          {
            key: "X-Robots-Tag",
            value: "noindex, nofollow, noarchive, nosnippet, noimageindex",
          },
          {
            key: "Cache-Control",
            value: "private, no-store, no-cache, must-revalidate",
          },
        ],
      },
    ];
  },
  async rewrites() {
    return {
      // The Reaction ZIP route streams its body without the rewrite's clone limit.
      fallback: [{
        source: '/api/:path*',
        destination: process.env.API_URL ? `${process.env.API_URL}/:path*` : 'http://localhost:8080/:path*',
      }],
    };
  },
  async redirects() {
    return [
      {
        source: '/home',
        destination: '/',
        permanent: true,
      },
    ];
  },
};

export default nextConfig;
