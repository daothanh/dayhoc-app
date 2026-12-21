package vn.dayhoc.app.shell

import org.junit.Assert.assertEquals
import org.junit.Test
import vn.dayhoc.app.core.session.Roles

/** Vai trò → không gian: Phụ huynh mở ParentSpace (NA-11a), Học sinh vẫn là màn chờ. */
class SpaceRouteTest {
    @Test
    fun `phu huynh mo ParentRoute, hoc sinh van StudentRoute`() {
        assertEquals(TeacherRoute, spaceRoute(Roles.TEACHER))
        assertEquals(ParentRoute, spaceRoute(Roles.PARENT))
        assertEquals(StudentRoute, spaceRoute(Roles.STUDENT))
    }
}
