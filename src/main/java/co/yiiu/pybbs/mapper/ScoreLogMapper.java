package co.yiiu.pybbs.mapper;

import co.yiiu.pybbs.model.ScoreLog;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import co.yiiu.pybbs.util.MyPage;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Date;
import java.util.List;
import java.util.Map;

public interface ScoreLogMapper extends BaseMapper<ScoreLog> {

    /** 后台积分明细：带用户名，按时间倒序；条件都可以不传。分页插件会按 page 分页并把总数写进 page */
    @Select("<script>select l.id, l.user_id as userId, u.username, l.score, l.balance, l.type, l.detail, l.ref_id as refId, "
            + "l.in_time as inTime from score_log l left join `user` u on u.id = l.user_id "
            + "<where>"
            + "<if test='userId != null'> and l.user_id = #{userId}</if>"
            + "<if test='type != null'> and l.type = #{type}</if>"
            + "<if test='start != null'> and l.in_time &gt;= #{start}</if>"
            + "<if test='end != null'> and l.in_time &lt; #{end}</if>"
            + "</where> order by l.id desc</script>")
    List<Map<String, Object>> selectForAdmin(MyPage<Map<String, Object>> page, @Param("userId") Integer userId,
                                              @Param("type") String type, @Param("start") Date start,
                                              @Param("end") Date end);

    /** 同样条件下积分增加、减少的合计（后台列表上方的汇总） */
    @Select("<script>select coalesce(sum(case when score &gt; 0 then score else 0 end), 0) as gain, "
            + "coalesce(sum(case when score &lt; 0 then score else 0 end), 0) as spend from score_log "
            + "<where>"
            + "<if test='userId != null'> and user_id = #{userId}</if>"
            + "<if test='type != null'> and type = #{type}</if>"
            + "<if test='start != null'> and in_time &gt;= #{start}</if>"
            + "<if test='end != null'> and in_time &lt; #{end}</if>"
            + "</where></script>")
    Map<String, Object> sumForAdmin(@Param("userId") Integer userId, @Param("type") String type,
                                    @Param("start") Date start, @Param("end") Date end);
}
