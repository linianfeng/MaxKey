<!DOCTYPE html>
<html lang="zh-CN">
<head>
    <#include "authorize_common.ftl">
    <#if model.oauth_approval??>
        <script>
            window.top.location.href = "${model.authorizeApproveUri?js_string}?oauth_approval=${model.oauth_approval?js_string}";
        </script>
    </#if>
</head>
<body>
    <#if !model.oauth_approval??>
        <p role="alert">授权请求已失效，请返回应用重新发起登录。</p>
    </#if>
</body>
</html>
