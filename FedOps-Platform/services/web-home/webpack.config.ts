import path from 'path';
import ReactRefreshWebpackPlugin from '@pmmmwh/react-refresh-webpack-plugin';
import webpack, { Configuration as WebpackConfiguration } from 'webpack';
import { Configuration as WebpackDevServerConfiguration } from 'webpack-dev-server';
import HtmlWebpackPlugin from 'html-webpack-plugin';
import dotenv from 'dotenv';
dotenv.config();

interface Configuration extends WebpackConfiguration {
  devServer?: WebpackDevServerConfiguration;
}

import ForkTsCheckerWebpackPlugin from 'fork-ts-checker-webpack-plugin';

const isDevelopment = process.env.NODE_ENV !== 'production';
// 사이트는 ccl.gachon.ac.kr/fedops/ 아래에서 서빙된다. 바꾸면 src/config/links.ts의 BASE_PATH,
// index.html의 runtime-config 경로, nginx.conf, Dockerfile도 함께 바꾼다.
const BASE_PATH = '/fedops/';

const reactEnvKeys = Object.keys(process.env)
  .filter((key) => key.startsWith('REACT_APP_'))
  .reduce<Record<string, string | undefined>>(
    (acc, key) => {
      acc[key] = process.env[key];
      return acc;
    },
    { NODE_ENV: process.env.NODE_ENV }
  );

const config: Configuration = {
  name: 'fedops-scafolding',
  mode: isDevelopment ? 'development' : 'production',
  devtool: !isDevelopment ? 'hidden-source-map' : 'eval',
  resolve: {
    extensions: ['.js', '.jsx', '.ts', '.tsx', '.json'],
    alias: {
      '@src': path.resolve(__dirname, 'src'),
      '@hooks': path.resolve(__dirname, 'src/hooks'),
      '@components': path.resolve(__dirname, 'src/components'),
      '@layouts': path.resolve(__dirname, 'src/layouts'),
      '@pages': path.resolve(__dirname, 'src/pages'),
      '@typings': path.resolve(__dirname, 'typings'),
      '@theme': path.resolve(__dirname, 'src/theme'),
      '@assets': path.resolve(__dirname, 'src/assets'),
    },
  },
  entry: {
    app: './client',
  },
  module: {
    rules: [
      {
        test: /\.tsx?$/,
        loader: 'babel-loader',
        options: {
          presets: [
            [
              '@babel/preset-env',
              {
                targets: { browsers: ['defaults', 'not IE 11'] },
              },
            ],
            '@babel/preset-react',
            '@babel/preset-typescript',
          ],
          env: {
            development: {
              plugins: [require.resolve('react-refresh/babel')],
            },
          },
        },
        exclude: path.join(__dirname, 'node_modules'),
      },
      {
        test: /\.css?$/,
        use: ['style-loader', 'css-loader'],
      },
      {
        test: /\.svg$/,
        issuer: /\.[jt]sx?$/,
        use: [
          {
            loader: '@svgr/webpack',
            options: {
              svgo: true,
              titleProp: true,
              ref: true,
            },
          },
          {
            loader: 'url-loader',
            options: {
              limit: 8192,
              name: 'static/media/[name].[hash:8].[ext]',
            },
          },
        ],
      },
      {
        test: /\.(png|jpe?g|gif)$/i,
        type: 'asset/resource',
      },
    ],
  },
  plugins: [
    new HtmlWebpackPlugin({
      template: './index.html',
      // publicPath: isDevelopment ? '/' : '/dist/',
    }),
    new ForkTsCheckerWebpackPlugin({
      async: false,
      // eslint: {
      //   files: "./src/**/*",
      // },
    }),
    new webpack.DefinePlugin({
      'process.env': JSON.stringify(reactEnvKeys),
    }),
    ...(isDevelopment ? [new ReactRefreshWebpackPlugin()] : []),
    new webpack.EnvironmentPlugin({
      NODE_ENV: isDevelopment ? 'development' : 'production',
    }),
  ],
  output: {
    path: path.join(__dirname, 'dist'),
    // 배포 이미지의 nginx가 .js에 immutable 캐시를 걸므로 production 파일명에 해시를 넣는다
    filename: isDevelopment ? '[name].js' : '[name].[contenthash].js',
    chunkFilename: isDevelopment ? '[id].js' : '[id].[contenthash].js',
    publicPath: BASE_PATH,
  },
  devServer: {
    historyApiFallback: { index: `${BASE_PATH}index.html` }, // react router
    port: 4316,
    open: [BASE_PATH],
    devMiddleware: { publicPath: BASE_PATH },
    static: { directory: path.resolve(__dirname), publicPath: BASE_PATH },
    hot: true,
  },
};

export default config;
