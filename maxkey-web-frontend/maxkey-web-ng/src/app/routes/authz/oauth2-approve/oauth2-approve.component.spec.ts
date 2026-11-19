/*
 * Copyright [2022] [MaxKey of copyright http://www.maxkey.top]
 * 
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * 
 *     http://www.apache.org/licenses/LICENSE-2.0
 * 
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
 

import { ChangeDetectorRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { Subject, of } from 'rxjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { Oauth2ApproveService } from '../../../service/oauth2-approve.service';
import { Oauth2ApproveComponent } from './oauth2-approve.component';

describe('OAuth2 授权确认', () => {
  const ticket = '8bc2c231-2e57-4b80-98d3-20ba25f3096c';
  const details = { clientId: 'voion-test', appName: '智能派车测试', approval_prompt: 'auto' };
  let component: Oauth2ApproveComponent;
  let get: ReturnType<typeof vi.fn>;
  let submit: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    get = vi.fn();
    submit = vi.fn();
    TestBed.configureTestingModule({
      providers: [
        { provide: Oauth2ApproveService, useValue: { get, approval: submit } },
        { provide: ChangeDetectorRef, useValue: { markForCheck: vi.fn() } },
        { provide: ActivatedRoute, useValue: { snapshot: { queryParamMap: convertToParamMap({ oauth_approval: ticket }) } } }
      ]
    });
    component = TestBed.runInInjectionContext(() => new Oauth2ApproveComponent());
  });

  it('旧票据返回失效提示，禁止手工或自动提交', () => {
    get.mockReturnValue(of({ code: 2 }));
    component.ngOnInit();
    component.onSubmit();
    expect(component.error).toContain('授权请求已失效');
    expect(component.details).toBeNull();
    expect(submit).not.toHaveBeenCalled();
  });

  it('新票据按 auto 策略自动提交一次，进行中忽略双击', () => {
    get.mockReturnValue(of({ code: 0, data: details }));
    submit.mockReturnValue(new Subject());
    component.ngOnInit();
    component.onSubmit();
    expect(submit).toHaveBeenCalledExactlyOnceWith(ticket, true);
  });
});
