import { Component, inject, OnInit } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { DA_SERVICE_TOKEN } from '@delon/auth';
import { I18nPipe } from '@delon/theme';

import { AuthnService } from '../../service/authn.service';
import { knowHost } from '../../shared/utils/knowhost';
import { HeaderI18n } from '../basic/widgets/i18n';

/** 旺盈集团认证页面框架，兼容租户自定义品牌及现有认证子路由。 */
@Component({
  selector: 'layout-passport',
  templateUrl: './passport.html',
  styleUrls: ['./passport.less'],
  imports: [RouterOutlet, HeaderI18n, I18nPipe]
})
export class LayoutPassport implements OnInit {
  private tokenSrv = inject(DA_SERVICE_TOKEN);

  /** 页脚展示的当前版权年份。 */
  copyrightYear = new Date().getFullYear();
  private authnService = inject(AuthnService);
  /** 当前租户的自定义标识、名称及认证页标题。 */
  inst: any;

  /** 进入匿名认证框架时清理原有令牌。 */
  constructor() {
    this.tokenSrv.clear();
  }

  /** 加载租户品牌；后台配置的自定义标识优先于集团默认视觉。 */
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
