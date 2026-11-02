import { Component, inject, signal, OnInit } from '@angular/core';
import { RouterLink, RouterOutlet, Router } from '@angular/router';
import { I18nPipe, SettingsService } from '@delon/theme';
import { SettingDrawerModule } from '@delon/theme/setting-drawer';
import { ThemeBtnComponent } from '@delon/theme/theme-btn';
import { environment } from '@env/environment';
import { NzAvatarModule } from 'ng-zorro-antd/avatar';
import { NzDropdownModule } from 'ng-zorro-antd/dropdown';
import { NzIconModule } from 'ng-zorro-antd/icon';
import { NzMenuModule } from 'ng-zorro-antd/menu';
import { NzTooltipModule } from 'ng-zorro-antd/tooltip';

import { HeaderClearStorage } from './widgets/clear-storage';
import { HeaderFullScreen } from './widgets/fullscreen';
import { HeaderI18n } from './widgets/i18n';
import { HeaderIcon } from './widgets/icon';
import { HeaderNotify } from './widgets/notify';
import { HeaderRTL } from './widgets/rtl';
import { HeaderSearch } from './widgets/search';
import { HeaderTask } from './widgets/task';
import { HeaderUser } from './widgets/user';
import { AuthnService } from '../../service/authn.service';
import { versionedAsset } from '../../shared/branding';
import { knowHost } from '../../shared/utils/knowhost';
import { LayoutDefaultModule, LayoutDefaultOptions } from '../../theme/layout-default';

/** 管理控制台布局；沿用现有菜单和权限出口，并统一集团品牌展示。 */
@Component({
  selector: 'layout-basic',
  templateUrl: './basic.html',
  styleUrls: ['./basic.less'],
  imports: [
    RouterOutlet,
    RouterLink,
    I18nPipe,
    LayoutDefaultModule,
    NzIconModule,
    NzMenuModule,
    NzDropdownModule,
    NzAvatarModule,
    SettingDrawerModule,
    ThemeBtnComponent,
    NzTooltipModule,
    //HeaderSearch,
    //HeaderNotify,
    //HeaderTask,
    //HeaderIcon,
    HeaderRTL,
    HeaderI18n,
    HeaderClearStorage,
    HeaderFullScreen,
    HeaderUser
  ]
})
export class LayoutBasic implements OnInit {
  inst: any;
  product = { category: 'Evaluation', verify: false };
  copyrightYear = new Date().getFullYear();
  readonly user = inject(SettingsService).user;
  /** 页眉标识与登录页使用相同的版本地址。 */
  readonly groupLogo = versionedAsset('./assets/voion/logo.png');
  private readonly router = inject(Router);
  private readonly authnService = inject(AuthnService);
  /** 框架导航区域使用集团图标，完整标识在当前布局的页眉中显式展示。 */
  protected options: LayoutDefaultOptions = {
    logoExpanded: versionedAsset('./assets/voion/voion-auth-favicon.png'),
    logoCollapsed: versionedAsset('./assets/voion/voion-auth-favicon.png')
  };
  protected searchToggleStatus = signal(false);
  protected showSettingDrawer = !environment.production;

  profile(): void {
    this.router.navigateByUrl('/config/profile');
  }

  changePassword(): void {
    this.router.navigateByUrl('/config/password');
  }

  ngOnInit(): void {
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
