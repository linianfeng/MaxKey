import { Component, inject, OnInit } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { DA_SERVICE_TOKEN } from '@delon/auth';
import { I18nPipe } from '@delon/theme';

import { AuthnService } from '../../service/authn.service';
import { versionedAsset } from '../../shared/branding';
import { knowHost } from '../../shared/utils/knowhost';
import { HeaderI18n } from '../basic/widgets/i18n';

/** 管理端认证页面的集团品牌框架，保留机构配置及认证子路由。 */
@Component({
  selector: 'layout-passport',
  templateUrl: './passport.html',
  styleUrls: ['./passport.less'],
  imports: [RouterOutlet, HeaderI18n, I18nPipe]
})
export class LayoutPassport implements OnInit {
  private tokenSrv = inject(DA_SERVICE_TOKEN);
  /** 页脚显示的当前年份。 */
  readonly copyrightYear = new Date().getFullYear();
  /** 集团标识使用版本地址，绕过旧部署缺失图片产生的缓存。 */
  readonly groupLogo = versionedAsset('./assets/voion/logo.png');
  /** 与员工端同源的集团制造业配图。 */
  readonly manufacturingImage = versionedAsset('./assets/voion/manufacturing.jpg');

  private authnService = inject(AuthnService);
  /** 机构的显示配置；集团入口由品牌策略选择默认布局。 */
  inst: any;

  /** 进入独立的管理登录区时清理旧管理令牌。 */
  constructor() {
    this.tokenSrv.clear();
  }

  /** 加载机构配置，并保留其他组织通过域名定制标题和标识的能力。 */
  ngOnInit(): void {
    this.tokenSrv.clear();
    this.inst = this.authnService.getInst();
    if (this.inst == null) {
      this.inst = { custom: false };
      this.authnService.initInst().subscribe(res => {
        this.authnService.setInst(res.data, !knowHost());
        this.inst = this.authnService.getInst();
      });
    }
  }
}
