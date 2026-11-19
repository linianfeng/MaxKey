import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { ALAIN_I18N_TOKEN, provideAlain } from '@delon/theme';
import { NZ_MODAL_DATA, NzModalRef } from 'ng-zorro-antd/modal';
import { NEVER, of } from 'rxjs';

import { UserEditerComponent } from './user-editer/user-editer.component';
import { UsersComponent } from './users.component';
import { TreeNodes } from '../../../entity/TreeNodes';
import { OrganizationsService } from '../../../service/organizations.service';
import { UsersService } from '../../../service/users.service';
import { ICONS } from '../../../../style-icons';
import { ICONS_AUTO } from '../../../../style-icons-auto';

describe('用户管理历史状态', () => {
  const statusKey = 'mxk.users.status.uninitialized';
  const legacyUser = { id: 'legacy', username: 'legacy', displayName: '旧账号', status: 0 };

  beforeEach(() => {
    const treeNodes = new TreeNodes(false);
    treeNodes.nodes = [];
    TestBed.configureTestingModule({
      imports: [UsersComponent, UserEditerComponent],
      providers: [
        provideRouter([]),
        provideAlain({ icons: [...ICONS_AUTO, ...ICONS] }),
        { provide: ALAIN_I18N_TOKEN, useValue: { fanyi: (key: string) => key, change: NEVER } },
        { provide: OrganizationsService, useValue: { tree: () => NEVER } },
        {
          provide: UsersService,
          useValue: {
            fetch: () => of({ data: { rows: [legacyUser], records: 1 } }),
            get: () => of({ data: legacyUser })
          }
        },
        { provide: NZ_MODAL_DATA, useValue: { isEdit: true, id: legacyUser.id, treeNodes } },
        { provide: NzModalRef, useValue: { updateConfig: () => {} } }
      ]
    });
  });

  it('在人员列表中显示状态 0 的标签', async () => {
    const fixture = TestBed.createComponent(UsersComponent);
    fixture.detectChanges();
    await expect.poll(() => fixture.nativeElement.querySelector('tbody tr')?.textContent).toContain(statusKey);
  });

  it('在编辑页显示旧状态并保留状态值', async () => {
    const fixture = TestBed.createComponent(UserEditerComponent);
    fixture.detectChanges();
    await expect.poll(() => fixture.nativeElement.querySelector('#status')?.textContent).toContain(statusKey);
    expect(fixture.componentInstance.form.model.str_status).toBe('0');
  });
});
