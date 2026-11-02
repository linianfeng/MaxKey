import { ChangeDetectionStrategy, Component, booleanAttribute, inject, DOCUMENT, input } from '@angular/core';
import { I18NService } from '@core';
import { ALAIN_I18N_TOKEN, I18nPipe, SettingsService } from '@delon/theme';
import { NzDropdownModule } from 'ng-zorro-antd/dropdown';
import { NzIconModule } from 'ng-zorro-antd/icon';
import { NzMenuModule } from 'ng-zorro-antd/menu';

/** 管理端语言选择器；使用原生按钮支持点击和键盘打开菜单。 */
@Component({
  selector: 'header-i18n',
  template: `
    <button
      type="button"
      nz-dropdown
      [nzDropdownMenu]="langMenu"
      nzPlacement="bottomRight"
      nzTrigger="click"
      [attr.aria-label]="'menu.lang' | i18n"
    >
      <nz-icon nzType="global" />
      @if (showLangText()) {
        {{ 'menu.lang' | i18n }}
        <nz-icon nzType="down" />
      }
    </button>
    <nz-dropdown-menu #langMenu="nzDropdownMenu">
      <ul nz-menu>
        @for (item of langs; track $index) {
          <li nz-menu-item [nzSelected]="item.code === curLangCode" (click)="change(item.code)">
            <span role="img" [attr.aria-label]="item.text" class="pr-xs">{{ item.abbr }}</span>
            {{ item.text }}
          </li>
        }
      </ul>
    </nz-dropdown-menu>
  `,
  host: {
    class: 'flex-1'
  },
  styles: `
    button {
      cursor: pointer;
      padding: 4px;
      border: 0;
      border-radius: 4px;
      font: inherit;
      color: inherit;
      background: transparent;
    }
    button:focus-visible {
      outline: 2px solid #ed4b18;
      outline-offset: 3px;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [I18nPipe, NzDropdownModule, NzIconModule, NzMenuModule]
})
export class HeaderI18n {
  private readonly settings = inject(SettingsService);
  private readonly i18n = inject<I18NService>(ALAIN_I18N_TOKEN);
  private readonly doc = inject(DOCUMENT);

  /** 是否在语言图标旁显示文字。 */
  readonly showLangText = input(true, { transform: booleanAttribute });

  protected readonly langs = this.i18n.getLangs();
  protected readonly curLangCode = this.settings.layout.lang;

  /** 加载所选语言并刷新当前页面，使界面与本地语言设置保持一致。 */
  protected change(lang: string): void {
    const spinEl = this.doc.createElement('div');
    spinEl.setAttribute('class', `page-loading ant-spin ant-spin-lg ant-spin-spinning`);
    spinEl.innerHTML = `<span class="ant-spin-dot ant-spin-dot-spin"><i></i><i></i><i></i><i></i></span>`;
    this.doc.body.appendChild(spinEl);

    this.i18n.loadLangData(lang).subscribe(res => {
      this.i18n.use(lang, res);
      this.settings.setLayout('lang', lang);
      setTimeout(() => this.doc.location.reload());
    });
  }
}
