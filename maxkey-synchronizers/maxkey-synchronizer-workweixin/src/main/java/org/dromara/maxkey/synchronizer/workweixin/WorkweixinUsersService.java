/*
 * Copyright [2021] [MaxKey of copyright http://www.maxkey.top]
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


package org.dromara.maxkey.synchronizer.workweixin;

import org.apache.commons.lang3.StringUtils;
import org.dromara.maxkey.authn.erp.ErpAuthenticationException;
import org.dromara.maxkey.constants.ConstsStatus;
import org.dromara.maxkey.entity.SynchroAssociation;
import org.dromara.maxkey.entity.SynchroRelated;
import org.dromara.maxkey.entity.idm.Organizations;
import org.dromara.maxkey.entity.idm.UserInfo;
import org.dromara.maxkey.http.HttpRequestAdapter;
import org.dromara.maxkey.persistence.service.SynchroAssociationService;
import org.dromara.maxkey.synchronizer.AbstractSynchronizerService;
import org.dromara.maxkey.synchronizer.ISynchronizerService;
import org.dromara.maxkey.synchronizer.workweixin.entity.WorkWeixinUsers;
import org.dromara.maxkey.synchronizer.workweixin.entity.WorkWeixinUsersResponse;
import org.dromara.maxkey.util.JsonUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;

import java.lang.reflect.InvocationTargetException;
import java.sql.Types;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static org.dromara.maxkey.synchronizer.utils.FieldUtil.*;

@Service
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class WorkweixinUsersService extends AbstractSynchronizerService implements ISynchronizerService {
    final static Logger _logger = LoggerFactory.getLogger(WorkweixinUsersService.class);

    private static final Integer USER_TYPE = 1;
    String access_token;

    static String USERS_URL = "https://qyapi.weixin.qq.com/cgi-bin/user/list?access_token=%s&department_id=%s&fetch_child=0";

    private final WecomErpDirectoryService directory;

    /** @param directory 企业微信 ERP 托管目录入口。 */
    public WorkweixinUsersService(WecomErpDirectoryService directory) {
        this.directory = directory;
    }

    /** 拉取各部门成员并按当前任务的身份策略写入，ERP 模式只更新托管资料。 */
    @Override
    public void sync() {
        _logger.info("Sync Workweixin Users...");
        boolean managed = directory.manages(synchronizer);
        try {
            // 获取前面已经拉取下来的微信部门同步记录
            List<SynchroRelated> synchroRelatedOrgList = synchroRelatedService.findOrgs(this.synchronizer);
            Map<String, Organizations> managedDepartments = managed ? loadManagedDepartments(synchroRelatedOrgList) : Map.of();
            Set<String> unresolvedDepartments = new HashSet<>();
            // 加载同步器的历史数据
            Map<String, SynchroRelated> userRelationHistoryMap = managed ? Map.of() : loadUserRelationHistory();

            // 获取同步器的字段映射
            Map<String, String> fieldMap = getFieldMap(Long.parseLong(synchronizer.getId()));
            boolean fetchFailed = false;
            for (SynchroRelated relatedOrg : synchroRelatedOrgList) {
                // 根据微信部门ID，拉取微信用户列表, 这里拉取的是直属员工
                HttpRequestAdapter request = new HttpRequestAdapter();
                String responseBody = request.get(String.format(USERS_URL, access_token, relatedOrg.getOriginId()));
                WorkWeixinUsersResponse usersResponse = JsonUtils.stringToObject(responseBody, WorkWeixinUsersResponse.class);
                _logger.trace("response : {}", responseBody);

                if (usersResponse == null || usersResponse.getErrcode() != 0 || usersResponse.getUserlist() == null) {
                    fetchFailed = true;
                    _logger.warn("[同步微信用户] 拉取部门 {} (originId={}) 用户失败, errcode={}, errmsg={}",
                            relatedOrg.getObjectName(), relatedOrg.getOriginId(),
                            usersResponse == null ? "null" : usersResponse.getErrcode(),
                            usersResponse == null ? "null" : usersResponse.getErrmsg());
                    continue;
                }

                for (WorkWeixinUsers wxUser : usersResponse.getUserlist()) {
                    String originId = wxUser.getUserid();
                    if (StringUtils.isBlank(originId)) {
                        // 失去成员主键时无法判断哪些历史成员缺失，跳过本轮停用。
                        fetchFailed = true;
                        continue;
                    }
                    if (!managed) {
                        userRelationHistoryMap.remove(originId);
                        if (directoryStatus(wxUser.getStatus()) == null) {
                            _logger.warn("[同步微信用户] 任务 {} 成员 {} 的状态缺失或未知，保留现状",
                                    synchronizer.getId(), originId);
                            continue;
                        }
                    }
                    // 依次处理每个员工
                    // 根据员工信息，构建MaxKey用户信息
                    UserInfo maxkeyUserNew = buildUserInfoByFiledMap(wxUser, fieldMap);
                    String mainDepartment = String.valueOf(wxUser.getMain_department());
                    if (managed) {
                        // 当前组织记录提供部门名，历史同步关系只用来找到本地主键。
                        Organizations department = managedDepartments.get(mainDepartment);
                        maxkeyUserNew.setDepartmentId(department == null ? null : department.getId());
                        maxkeyUserNew.setDepartment(department == null ? null : department.getOrgName());
                        if (department == null && unresolvedDepartments.add(mainDepartment)) {
                            _logger.warn("[同步微信用户] 任务 {} 的主部门 {} 无唯一有效组织映射，保留原部门",
                                    synchronizer.getId(), mainDepartment);
                        }
                        syncManagedMember(originId, maxkeyUserNew);
                        continue;
                    }

                    // 从 synchroRelatedOrgList 中找到对应的 MaxKey 部门ID
                    synchroRelatedOrgList.stream().filter(syncInfo -> StringUtils.equals(syncInfo.getOriginId(), mainDepartment))
                            .findFirst()
                            .ifPresent(orgRelInfo -> {
                                maxkeyUserNew.setDepartmentId(orgRelInfo.getObjectId());
                                maxkeyUserNew.setDepartment(orgRelInfo.getObjectName());
                            });


                    // 按任务内固定的来源 UserId 查历史；资料映射（包括工号）不参与身份查重。
                    SynchroRelated userSyncRecord = synchroRelatedService.findByOriginId(synchronizer, originId, UserInfo.CLASS_TYPE);
                    UserInfo existingUser = userSyncRecord == null ? null : userInfoService.get(userSyncRecord.getObjectId());
                    UserInfo usernameOwner = userInfoService.findByUsernameAndInstId(maxkeyUserNew.getUsername(), synchronizer.getInstId());
                    if (usernameOwner != null && (existingUser == null || !usernameOwner.getId().equals(existingUser.getId()))) {
                        _logger.warn("[同步微信用户] 任务 {} 成员 {} 的登录名已被占用，跳过同步", synchronizer.getId(), originId);
                        continue;
                    }
                    // 旧任务须明确选择状态映射才能启用普通账号，避免补齐状态时开放历史初始密码。
                    if (maxkeyUserNew.getStatus() == ConstsStatus.ACTIVE && !"status".equals(fieldMap.get("status"))
                            && (existingUser == null || existingUser.getStatus() != ConstsStatus.ACTIVE)) {
                        maxkeyUserNew.setStatus(ConstsStatus.INACTIVE);
                    }

                    // 现在需要进行一些场景判断 , 大致应该是分成了4种情况
                    // 1. 有同步记录, 用户存在  -> 更新用户信息
                    // 2. 有同步记录, 用户不存在  -> 重新创建用户
                    // 3. 无同步记录, 用户存在  -> 说明是手工创建的用户, 手动创建的用户应当是不能直接关联, 因为无法确认 这个用户和企业微信同步过来的用户是同一个人
                    // 4. 无同步记录, 用户不存在  -> 正常创建用户

                    //

                    if (userSyncRecord != null) {
                        // 说明之前 已经同步过, 但是同步过也不代表用户一定存在, 可能被删除了
                        if (existingUser != null) {
                            if (!synchronizer.getInstId().equals(existingUser.getInstId())
                                    || "VOION_ERP".equals(existingUser.getCreatedBy())) {
                                _logger.warn("[同步微信用户] 任务 {} 成员 {} 的同步目标不属于本任务", synchronizer.getId(), originId);
                                continue;
                            }
                            _logger.info("[同步微信用户] 用户 {} {} 已存在, 进行信息更新", wxUser.getUserid(), wxUser.getName());
                            // 用户存在, 那么就是这个用户, 不需要重新创建了, 但是用户的信息需要更新一下, fieldMap key 中的字段是需要更新的, 但是以防配置有问题 部分字段还是需要排除的
                            updateExistingUserInfo(fieldMap, maxkeyUserNew, existingUser);
                            // 直接更新到数据库就完事了
                            userInfoService.update(existingUser);
                            continue;


                        } else {
                            _logger.info("[同步微信用户] 用户 {} {} 被删除了, 重新创建用户", wxUser.getUserid(), wxUser.getName());
                            // 用户不存在, 说明被删除了, 那么就重新创建一个用户 仍然使用原用户的Id  objectId maxkey 里面的用户ID
                            maxkeyUserNew.setId(userSyncRecord.getObjectId());
                        }
                    } else {
                        _logger.info("[同步微信用户] 用户 {} {} 不存在, 正常创建用户", wxUser.getUserid(), wxUser.getName());
                        // 到这里应该是正常创建用户的流程
                        maxkeyUserNew.setId(maxkeyUserNew.generateId()); // 使用一个新的Id

                    }


                    _logger.debug("userInfo : {}", maxkeyUserNew);
                    // 设置密码
                    maxkeyUserNew.setPassword(maxkeyUserNew.getUsername() + UserInfo.DEFAULT_PASSWORD_SUFFIX);
                    // 只插入新账号，避免并发创建的同名账号被同步器更新。
                    if (!userInfoService.insert(maxkeyUserNew)) {
                        _logger.warn("[同步微信用户] 任务 {} 成员 {} 新建失败，未写入同步关系", synchronizer.getId(), originId);
                        continue;
                    }

                    SynchroRelated synchroRelated = new SynchroRelated(
                            maxkeyUserNew.getId(),          // objectId: maxkey 里面的用户ID
                            maxkeyUserNew.getUsername(),    // objectName: maxkey 里面的用户名
                            maxkeyUserNew.getDisplayName(), // displayName: maxkey 里面的显示名称
                            UserInfo.CLASS_TYPE,            // objectType: 对象类型 是用户
                            synchronizer.getId(),           // jobId: 同步器ID
                            synchronizer.getName(),         // jobName: 同步器名称
                            wxUser.getUserid(),             // originId: 企业微信用户ID
                            wxUser.getName(),               // originName: 企业微信用户名
                            wxUser.getUserid(),             // originId2: 企业微信用户ID
                            "",                             // originId3: 暂无
                            synchronizer.getInstId());      // instId: 机构ID

                    synchroRelatedService.updateSynchroRelated(
                            this.synchronizer, synchroRelated, UserInfo.CLASS_TYPE);

                    socialsAssociate(synchroRelated, "workweixin");
                }
            }

            if (fetchFailed) {
                if (managed) throw new IllegalStateException("部分企业微信部门的成员未能同步");
                _logger.warn("[同步微信用户] 存在部门用户拉取失败，跳过缺失用户禁用流程。");
                return;
            }

            // 企微可见范围缩小不能停用由 ERP 管理的登录身份。
            if (!managed) disableMissingUsers(userRelationHistoryMap);
        } catch (Exception e) {
            _logger.error("[同步微信用户] 同步用户失败", e);
            if (managed) throw new IllegalStateException("企业微信 ERP 用户同步失败", e);
        }

    }

    /** 只采纳任务内唯一来源关系与本机构当前有效组织的对应，避免旧名称和跨机构引用。 */
    private Map<String, Organizations> loadManagedDepartments(List<SynchroRelated> relations) {
        Map<String, Organizations> activeOrganizations = new HashMap<>();
        organizationsService.find("instid = ? and status = ?",
                        new Object[]{synchronizer.getInstId(), ConstsStatus.ACTIVE}, new int[]{Types.VARCHAR, Types.INTEGER})
                .forEach(org -> activeOrganizations.put(org.getId(), org));
        Map<String, Organizations> departments = new HashMap<>();
        relations.stream().filter(relation -> StringUtils.isNotBlank(relation.getOriginId()))
                .collect(Collectors.groupingBy(SynchroRelated::getOriginId))
                .forEach((origin, matches) -> {
                    if (matches.size() != 1) return;
                    Organizations org = activeOrganizations.get(matches.getFirst().getObjectId());
                    if (org != null && StringUtils.isNotBlank(org.getOrgName())) departments.put(origin, org);
                });
        return departments;
    }

    /** 单个冲突成员进入待核对日志，来源服务故障则中止整次写入。 */
    private void syncManagedMember(String originId, UserInfo profile) {
        try {
            directory.synchronize(synchronizer, originId, profile);
        } catch (ErpAuthenticationException ex) {
            if ("SERVICE_UNAVAILABLE".equals(ex.getCode())) throw ex;
            _logger.warn("[同步微信用户] 任务 {} 成员 {} 待核对：{}", synchronizer.getId(), originId, ex.getCode());
        }
    }

    /** 更新目录资料和有效状态，账号主键、凭据和机构归 MaxKey 管理。 */
    private static void updateExistingUserInfo(Map<String, String> fieldMap, UserInfo maxkeyUserNew, UserInfo existingUser) {
        fieldMap.keySet().forEach(fieldName -> {
            // 排除这些字段不更新
            if (!StringUtils.equalsAny(fieldName, "id", "password", "instId", "userType", "status")) {
                try {
                    Object newValue = getFieldValue(maxkeyUserNew, fieldName);
                    setFieldValue(existingUser, fieldName, newValue);
                } catch (NoSuchMethodException | InvocationTargetException |
                         IllegalAccessException e) {
                    _logger.error("update existingUser error: fieldName: {}, error: {}", fieldName, e.getMessage());
                }
            }
        });
        // 额外设置一下 部门
        existingUser.setDepartmentId(maxkeyUserNew.getDepartmentId());
        existingUser.setDepartment(maxkeyUserNew.getDepartment());
        existingUser.setStatus(maxkeyUserNew.getStatus());
        existingUser.setUserState(maxkeyUserNew.getUserState());
    }

    public void postSync(UserInfo userInfo) {

    }

    /** 将企业微信成员转换为使用默认字段的本地资料。 */
    public UserInfo buildUserInfo(WorkWeixinUsers user) {
        UserInfo userInfo = new UserInfo();
        userInfo.setUsername(user.getUserid());//账号
        userInfo.setNickName(user.getAlias());//名字
        userInfo.setDisplayName(user.getName());//名字

        userInfo.setMobile(user.getMobile());//手机
        userInfo.setEmail(user.getEmail());
        userInfo.setGender(Integer.parseInt(user.getGender()));

        userInfo.setWorkPhoneNumber(user.getTelephone());//工作电话
        userInfo.setDepartmentId(user.getMain_department() + "");
        userInfo.setJobTitle(user.getPosition());//职务
        userInfo.setWorkAddressFormatted(user.getAddress());//工作地点

        userInfo.setStatus(Objects.requireNonNullElse(directoryStatus(user.getStatus()), ConstsStatus.INACTIVE));
        userInfo.setInstId(this.synchronizer.getInstId());
        return userInfo;
    }

    /** 按资料映射转换成员，状态有独立的转换规则，工号不参与身份匹配。 */
    public UserInfo buildUserInfoByFiledMap(WorkWeixinUsers user, Map<String, String> fieldMap) {
        UserInfo userInfo = new UserInfo();
        for (Map.Entry<String, String> entry : fieldMap.entrySet()) {

            String userInfoProperty = entry.getKey();
            String sourceProperty = entry.getValue();

            try {
                Object sourceValue = null;
                if ("status".equals(sourceProperty) || "status".equals(userInfoProperty)) continue;
                if (hasField(user.getClass(), sourceProperty)) {
                    sourceValue = getFieldValue(user, sourceProperty);
                }
                if (sourceValue != null) {
                    setFieldValue(userInfo, userInfoProperty, sourceValue);
                }

            } catch (NoSuchMethodException | InvocationTargetException | IllegalAccessException e) {
                _logger.error("buildUserInfoByFiledMap error: sourceProperty: {}, error: {}", sourceProperty, e.getMessage());
            }
        }

        userInfo.setUserType("EMPLOYEE");
        // 企微退出和禁用都不能登录，退出另外标记为离职，便于管理端核对。
        userInfo.setUserState(Integer.valueOf(5).equals(user.getStatus()) ? "WITHDRAWN" : "RESIDENT");
        userInfo.setInstId(this.synchronizer.getInstId());
        if (StringUtils.isBlank(userInfo.getUsername())) userInfo.setUsername(user.getUserid());
        userInfo.setStatus(Objects.requireNonNullElse(directoryStatus(user.getStatus()), ConstsStatus.INACTIVE));
        return userInfo;
    }

    /** 获取当前任务的用户资料字段映射。 */
    public Map<String, String> getFieldMap(Long jobId) {
        Map<String, String> userFieldMap = new HashMap<>();
        //根据job id查询属性映射表
        List<SynchroAssociation> syncJobConfigFieldList = synchroAssociationService.findBySyncId(jobId);
        //获取用户属性映射
        for (SynchroAssociation element : syncJobConfigFieldList) {
            if (Integer.parseInt(element.getObjectType()) == USER_TYPE.intValue()) {
                userFieldMap.put(element.getTargetField(), element.getSourceField());
            }
        }
        return userFieldMap;
    }

    /** 企微已禁用和退出的成员不能登录，未知状态由同步入口跳过并报告。 */
    private static Integer directoryStatus(Integer status) {
        return switch (status) {
            case 1 -> ConstsStatus.ACTIVE;
            case 2, 5 -> ConstsStatus.DISABLED;
            case 4 -> ConstsStatus.INACTIVE;
            case null, default -> null;
        };
    }


    public void setAccess_token(String access_token) {
        this.access_token = access_token;
    }

    /**
     * 加载当前同步器历史同步的企业微信用户映射，用于判定本次缺失用户。
     *
     * @return 以企业微信用户 originId 为键的同步关系映射
     */
    private Map<String, SynchroRelated> loadUserRelationHistory() {
        Map<String, SynchroRelated> _userRelationHistoryMap = new HashMap<>();
        List<SynchroRelated> historyRecords = synchroRelatedService.find(
                "instid = ? and syncId = ? and objecttype = ?",
                new Object[]{synchronizer.getInstId(), synchronizer.getId(), UserInfo.CLASS_TYPE},
                new int[]{Types.VARCHAR, Types.VARCHAR, Types.VARCHAR}
        );
        if (historyRecords != null) {
            for (SynchroRelated related : historyRecords) {
                _userRelationHistoryMap.put(related.getOriginId(), related);
            }
        }
        return _userRelationHistoryMap;
    }

    /**
     * 禁用本次企业微信未返回的历史同步用户，并将 userState 标记为 WITHDRAWN。
     *
     * @param _userRelationHistoryMap 尚未在本次同步中匹配到的历史同步关系
     */
    private void disableMissingUsers(Map<String, SynchroRelated> _userRelationHistoryMap) {
        if (_userRelationHistoryMap.isEmpty()) {
            _logger.info("[同步微信用户] 本次同步未发现需要禁用的历史用户。");
            return;
        }
        _logger.info("[同步微信用户] 发现 {} 个历史同步用户未出现在本次企业微信返回，开始禁用。", _userRelationHistoryMap.size());
        for (SynchroRelated orphanRelation : _userRelationHistoryMap.values()) {
            UserInfo localUser = userInfoService.get(orphanRelation.getObjectId());
            if (localUser == null || !synchronizer.getInstId().equals(localUser.getInstId())
                    || "VOION_ERP".equals(localUser.getCreatedBy())) {
                _logger.warn("[同步微信用户] 历史同步用户 originId={} (objectId={}) 在本地不存在，跳过禁用。", orphanRelation.getOriginId(), orphanRelation.getObjectId());
                continue;
            }
            if (localUser.getStatus() == ConstsStatus.DISABLED && "WITHDRAWN".equals(localUser.getUserState())) {
                _logger.debug("[同步微信用户] 用户 {} (originId={}) 已处于禁用且离职状态，跳过更新。", localUser.getUsername(), orphanRelation.getOriginId());
                continue;
            }
            localUser.setStatus(ConstsStatus.DISABLED);
            localUser.setUserState("WITHDRAWN");
            userInfoService.update(localUser);
            _logger.info("[同步微信用户] 用户 {} (originId={}) 已标记为禁用，userState=WITHDRAWN。", localUser.getUsername(), orphanRelation.getOriginId());
        }
    }
}
