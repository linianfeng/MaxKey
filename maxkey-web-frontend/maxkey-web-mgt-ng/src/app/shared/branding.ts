/** 无内容哈希的品牌资源版本；更新语言包、应用信息或品牌图片时同步递增。 */
const ASSET_REVISION = '20261101-admin-brand2';

/**
 * 为静态展示资源附加版本，避免浏览器沿用发布前缓存的语言、标题或图片错误响应。
 *
 * @param path 相对于管理前端 base href 的资源路径。
 * @returns 带当前界面版本的资源地址，保留已有查询参数。
 */
export function versionedAsset(path: string): string {
  return `${path}${path.includes('?') ? '&' : '?'}v=${ASSET_REVISION}`;
}
