package com.zeqi.worker.job51;

import com.microsoft.playwright.Page;
import java.net.URI;

/** 前程无忧的申请结果页和个人投递记录。结果页地址本身不能证明登录状态或投递结果。 */
public final class Job51ApplicationPages {
    private Job51ApplicationPages() {}

    public static final String HISTORY_URL = "https://i.51job.com/userset/my_apply.php?type=sh&lang=c";
    public static final String LOGIN_FORM_SELECTOR =
            "input#loginname, input[name='loginname'], form[action*='login'], .login-box, .login-container, .login_box";

    public static boolean isReceipt(String url) {
        if (url == null) return false;
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && "jobs.51job.com".equalsIgnoreCase(uri.getHost())
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443)
                    && "/applysuccess.php".equals(uri.getRawPath());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    /** 在官网「我的投递」的可见记录中核对主岗位链接，不读其他岗位内容，不点击链接。 */
    static boolean containsApplication(Page history, long expectedId) {
        return Boolean.TRUE.equals(history.evaluate("""
                id => {
                  if (location.origin !== 'https://i.51job.com' || location.pathname !== '/userset/my_apply.php') return false;
                  const rows = document.querySelectorAll(
                    '.apox .e, .myApply .e, .exrt .e, .myCont .e, [class*="apply"] [class*="item"]');
                  for (const row of rows) {
                    if (row.closest('aside, [role="complementary"], [class*="recommend" i], [class*="similar" i], [class*="guess" i]')) continue;
                    const link = row.querySelector('a[href*="jobs.51job.com/"], a[href*="/pc/jobdetail"]');
                    if (!link || !link.getClientRects().length || getComputedStyle(link).visibility !== 'visible') continue;
                    let url;
                    try { url = new URL(link.href); } catch { continue; }
                    if (url.username || url.password) continue;
                    if (url.origin === 'https://jobs.51job.com' && url.pathname.endsWith('/' + id + '.html')) return true;
                    if (url.origin === 'https://we.51job.com' && url.pathname === '/pc/jobdetail'
                        && url.searchParams.getAll('jobId').length === 1 && url.searchParams.get('jobId') === id) return true;
                  }
                  return false;
                }
                """, Long.toString(expectedId)));
    }
}
