package co.yiiu.pybbs.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 按 id 分批读出某张表某一列的文本，用来找出数据库里引用了哪些存储桶文件。
 * table / column 用 ${} 拼接，只能传 {@link co.yiiu.pybbs.service.impl.OrphanFileService} 里写死的白名单，不能传用户输入。
 */
public interface FileReferenceMapper {

    @Select("select id, ${column} as text from ${table} where id > #{afterId} and ${column} is not null order by id limit #{limit}")
    List<Row> page(@Param("table") String table, @Param("column") String column,
                   @Param("afterId") long afterId, @Param("limit") int limit);

    class Row {
        private Long id;
        private String text;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getText() { return text; }
        public void setText(String text) { this.text = text; }
    }
}
