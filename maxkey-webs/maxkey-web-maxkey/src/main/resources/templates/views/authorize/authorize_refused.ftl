<!DOCTYPE html>
<html >
<head>
    <title>Refuse To Access</title>
    <#include  "authorize_common.ftl">
</head>

<body>
<center>
    <form id="refuse_form" name="refuse_form" action="" method="get">
    
		<table style="width:400px">
			<tr>
				<td colspan='2'><@locale code="login.authz.refuse" /></td>
			</tr>
			<#-- 应用未登记时 model 为空是安全拒绝的合法状态，页面不能因此再次抛错。 -->
			<#if model??>
				<tr>
					<td><img src="${(model.iconBase64)!}"/></td><td>${(model.appName)!}</td>
				</tr>
				<tr style="display:none">
					<td>${(model.id)!}</td>
				</tr>
			</#if>
		</table>
	</form>
</center>
</body>
</html>
