const template = {
  "static_resources": {
    "listeners": [
      {
        "name": "android_flower_only",
        "address": {
          "socket_address": {
            "address": "0.0.0.0",
            "port_value": 10443
          }
        },
        "filter_chains": [
          {
            "transport_socket": {
              "name": "envoy.transport_sockets.tls",
              "typed_config": {
                "@type": "type.googleapis.com/envoy.extensions.transport_sockets.tls.v3.DownstreamTlsContext",
                "common_tls_context": {
                  "alpn_protocols": [
                    "h2"
                  ],
                  "tls_params": {
                    "tls_minimum_protocol_version": "TLSv1_2"
                  },
                  "tls_certificates": [
                    {
                      "certificate_chain": {
                        "filename": "/run/fedops-flower-tls/tls.crt"
                      },
                      "private_key": {
                        "filename": "/run/fedops-flower-tls/tls.key"
                      }
                    }
                  ]
                }
              }
            },
            "filters": [
              {
                "name": "envoy.filters.network.http_connection_manager",
                "typed_config": {
                  "@type": "type.googleapis.com/envoy.extensions.filters.network.http_connection_manager.v3.HttpConnectionManager",
                  "stat_prefix": "android_flower_only",
                  "codec_type": "HTTP2",
                  "stream_idle_timeout": "0s",
                  "route_config": {
                    "name": "android_flower_route",
                    "virtual_hosts": [
                      {
                        "name": "exact_campaign_host",
                        "domains": [
                          "__HOST__",
                          "__HOST__:443"
                        ],
                        "routes": [
                          {
                            "name": "exact_flower_join",
                            "match": {
                              "path": "/flwr.proto.FlowerService/Join",
                              "headers": [
                                {
                                  "name": ":method",
                                  "string_match": {
                                    "exact": "POST"
                                  }
                                }
                              ]
                            },
                            "route": {
                              "cluster": "flower_upstream",
                              "timeout": "0s"
                            },
                            "request_headers_to_remove": [
                              "authorization",
                              "x-fedops-gateway-secret"
                            ]
                          },
                          {
                            "match": {
                              "prefix": "/"
                            },
                            "direct_response": {
                              "status": 403
                            }
                          }
                        ]
                      }
                    ]
                  },
                  "http_filters": [
                    {
                      "name": "envoy.filters.http.ext_authz",
                      "typed_config": {
                        "@type": "type.googleapis.com/envoy.extensions.filters.http.ext_authz.v3.ExtAuthz",
                        "failure_mode_allow": false,
                        "http_service": {
                          "server_uri": {
                            "uri": "http://127.0.0.1:18091",
                            "cluster": "flower_authz",
                            "timeout": "20s"
                          }
                        },
                        "allowed_headers": {
                          "patterns": [
                            {
                              "exact": "authorization"
                            },
                            {
                              "exact": ":authority"
                            },
                            {
                              "exact": "host"
                            }
                          ]
                        }
                      }
                    },
                    {
                      "name": "envoy.filters.http.router",
                      "typed_config": {
                        "@type": "type.googleapis.com/envoy.extensions.filters.http.router.v3.Router"
                      }
                    }
                  ]
                }
              }
            ]
          }
        ]
      }
    ],
    "clusters": [
      {
        "name": "flower_authz",
        "type": "STATIC",
        "connect_timeout": "5s",
        "load_assignment": {
          "cluster_name": "flower_authz",
          "endpoints": [
            {
              "lb_endpoints": [
                {
                  "endpoint": {
                    "address": {
                      "socket_address": {
                        "address": "127.0.0.1",
                        "port_value": 18091
                      }
                    }
                  }
                }
              ]
            }
          ]
        }
      },
      {
        "name": "flower_upstream",
        "type": "STRICT_DNS",
        "connect_timeout": "5s",
        "load_assignment": {
          "cluster_name": "flower_upstream",
          "endpoints": [
            {
              "lb_endpoints": [
                {
                  "endpoint": {
                    "address": {
                      "socket_address": {
                        "address": "__SERVICE__",
                        "port_value": 80
                      }
                    }
                  }
                }
              ]
            }
          ]
        },
        "typed_extension_protocol_options": {
          "envoy.extensions.upstreams.http.v3.HttpProtocolOptions": {
            "@type": "type.googleapis.com/envoy.extensions.upstreams.http.v3.HttpProtocolOptions",
            "explicit_http_config": {
              "http2_protocol_options": {}
            }
          }
        }
      }
    ]
  },
  "overload_manager": {
    "refresh_interval": "0.25s",
    "resource_monitors": [
      {
        "name": "envoy.resource_monitors.global_downstream_max_connections",
        "typed_config": {
          "@type": "type.googleapis.com/envoy.extensions.resource_monitors.downstream_connections.v3.DownstreamConnectionsConfig",
          "max_active_downstream_connections": 32
        }
      }
    ]
  }
};
export function gatewayConfig(host,service) {
 if(!/^rt-[a-f0-9]{12}-[a-f0-9]{12}\.[a-z0-9.-]+$/.test(host)||!/^fl-server-service-[a-z0-9-]+\.[a-z0-9-]+\.svc\.cluster\.local$/.test(service))throw Error("FLOWER_JOIN_GATEWAY_TARGET_INVALID");
 return JSON.parse(JSON.stringify(template).replaceAll("__HOST__",host).replaceAll("__SERVICE__",service));
}
