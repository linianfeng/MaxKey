package org.dromara.maxkey.web.apis.identity.rest.directory;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 使用稳定 ID 顺序读取目录，SQL 中每个来源表都显式限制机构。 */
@Service
public class DirectoryReader {
    private final NamedParameterJdbcTemplate jdbc;

    /** 使用平台数据源，不接受请求传入连接串。 */
    public DirectoryReader(DataSource dataSource) {
        this.jdbc = new NamedParameterJdbcTemplate(dataSource);
    }

    /** 同一只读事务取得计数和组织页；支持当前 MySQL/PostgreSQL 部署。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DirectoryPage<DirectoryOrganization> organizations(String instId, int page, int size) {
        var parameters = parameters(instId, page, size);
        long count = jdbc.queryForObject("select count(*) from mxk_organizations where instid=:inst", parameters, Long.class);
        var rows = jdbc.query("""
                select id,instid,parentid,orgcode,orgname,sortindex,status from mxk_organizations
                where instid=:inst order by id limit :size offset :offset
                """, parameters, (rs, index) -> new DirectoryOrganization(rs.getString("id"), rs.getString("instid"),
                    rs.getString("parentid"), rs.getString("orgcode"), rs.getString("orgname"),
                    rs.getLong("sortindex"), rs.getObject("status", Integer.class)));
        return DirectoryPage.of(page, size, count, rows);
    }

    /** 用户页和完整任职在同一事务读取；一页最多三条查询，不逐用户查询兼职。 */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DirectoryPage<DirectoryUser> users(String instId, int page, int size) {
        var parameters = parameters(instId, page, size);
        long count = jdbc.queryForObject("select count(*) from mxk_userinfo where instid=:inst", parameters, Long.class);
        var memberships = new LinkedHashMap<String, List<DirectoryMembership>>();
        var rows = jdbc.query("""
                select id,instid,username,displayname,mobile,email,employeenumber,status,userstate,modifieddate
                from mxk_userinfo where instid=:inst order by id limit :size offset :offset
                """, parameters, (rs, index) -> {
                    var relations = new ArrayList<DirectoryMembership>();
                    memberships.put(rs.getString("id"), relations);
                    Timestamp modified = rs.getTimestamp("modifieddate");
                    return new DirectoryUser(rs.getString("id"), rs.getString("instid"), rs.getString("username"),
                        rs.getString("displayname"), rs.getString("mobile"), rs.getString("email"),
                        rs.getString("employeenumber"), rs.getObject("status", Integer.class), rs.getString("userstate"),
                        modified == null ? null : modified.toInstant().toString(), relations);
                });
        if (!rows.isEmpty()) {
            parameters.addValue("ids", new ArrayList<>(memberships.keySet()));
            // 不连接组织表过滤：悬空外部关系应暴露给消费者报错，不能伪装成任职已移除。
            jdbc.query("""
                    select id userid, departmentid, 1 primarymark from mxk_userinfo
                    where instid=:inst and id in (:ids) and departmentid is not null and departmentid<>''
                    union all
                    select userid,departmentid,0 primarymark from mxk_userinfo_adjunct
                    where instid=:inst and userid in (:ids) and departmentid is not null and departmentid<>''
                    """, parameters, rs -> {
                        var relation = new DirectoryMembership(rs.getString("departmentid"), rs.getInt("primarymark") == 1);
                        var list = memberships.get(rs.getString("userid"));
                        if (!list.contains(relation)) list.add(relation);
                    });
        }
        return DirectoryPage.of(page, size, count, rows);
    }

    /** 分页上限在入口核验；偏移使用 long，避免整数溢出。 */
    private static MapSqlParameterSource parameters(String instId, int page, int size) {
        return new MapSqlParameterSource(Map.of("inst", instId, "size", size, "offset", ((long) page - 1) * size));
    }
}
