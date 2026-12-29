extends Node3D

# Minimal Quest Gorilla-style movement prototype.
# The provided Unity Player.cs works by anchoring each colliding hand, moving
# the player opposite the hand movement, and carrying release velocity. This
# scene implements that idea for the walkable black floor.

const PLATE_SIZE: float = 80.0
const FLOOR_TOP: float = 0.0
const HAND_DOT_RADIUS: float = 0.085
const HAND_CONTACT_HEIGHT: float = 1.35
const MAX_HAND_STEP: float = 0.50
const MAX_PUSH_PER_FRAME: float = 0.25
const MAX_MOVE_SPEED: float = 6.0
const STICK_DEADZONE: float = 0.18
const STICK_WALK_SPEED: float = 2.8
const STICK_ACCELERATION: float = 10.0
const RELEASE_DECELERATION: float = 4.5

@onready var xr_origin: XROrigin3D = $XROrigin3D
@onready var head: XRCamera3D = $XROrigin3D/XRCamera3D
@onready var left_hand: XRController3D = $XROrigin3D/LeftHand
@onready var right_hand: XRController3D = $XROrigin3D/RightHand

var _hand_anchors: Dictionary = {}
var _was_touching_floor: Dictionary = {}
var _horizontal_velocity: Vector3 = Vector3.ZERO
var _left_dot: MeshInstance3D
var _right_dot: MeshInstance3D
var _xr_ready: bool = false


func _ready() -> void:
	_build_world()

	# Ask OpenXR for the controller grip (where the hand holds the controller),
	# not the aim pose (which sits forward of the controller).
	left_hand.pose = &"grip_pose"
	right_hand.pose = &"grip_pose"

	_left_dot = _make_hand_dot("LeftHandDot")
	_right_dot = _make_hand_dot("RightHandDot")

	var xr_interface: XRInterface = XRServer.find_interface("OpenXR")
	if xr_interface != null:
		if not xr_interface.is_initialized():
			xr_interface.initialize()
		if xr_interface.is_initialized():
			get_viewport().use_xr = true
			_xr_ready = true

	# The configured OpenXR reference space is STAGE (floor space), so keep
	# the origin on the tracked floor. Do not add an estimated head-height
	# offset: doing that before tracking starts can double the player's height.
	xr_origin.position.y = 0.0


func _physics_process(delta: float) -> void:
	_update_hand_dot(_left_dot, left_hand)
	_update_hand_dot(_right_dot, right_hand)

	if not _xr_ready:
		return

	var total_push: Vector3 = Vector3.ZERO
	var moving_hand_count: int = 0
	var touching_hand_count: int = 0

	for hand: XRController3D in [left_hand, right_hand]:
		var key: int = hand.get_instance_id()

		if not hand.get_is_active():
			_hand_anchors.erase(key)
			_was_touching_floor.erase(key)
			continue

		var hand_position: Vector3 = hand.global_position
		var touching: bool = _hand_is_on_plate(hand_position)
		var was_touching: bool = bool(_was_touching_floor.get(key, false))

		if touching:
			touching_hand_count += 1
			if was_touching and _hand_anchors.has(key):
				# Keep a planted hand fixed in world space. Moving the tracked
				# grip point creates an equal-and-opposite correction for XROrigin.
				var anchor: Vector3 = _hand_anchors[key]
				var correction: Vector3 = anchor - hand_position
				correction.y = 0.0
				if correction.length() > MAX_HAND_STEP:
					correction = correction.normalized() * MAX_HAND_STEP

				if correction.length() > 0.001:
					total_push += correction
					moving_hand_count += 1
			else:
				# First touch pins the hand. The vertical component is ignored
				# so the virtual hand can still move horizontally on the plate.
				_hand_anchors[key] = Vector3(
					hand_position.x,
					FLOOR_TOP + HAND_DOT_RADIUS,
					hand_position.z
				)
		else:
			_hand_anchors.erase(key)

		_was_touching_floor[key] = touching

	if moving_hand_count > 0:
		var push: Vector3 = (total_push / float(moving_hand_count)).limit_length(MAX_PUSH_PER_FRAME)
		xr_origin.position.x += push.x
		xr_origin.position.z += push.z
		_horizontal_velocity = (push / maxf(delta, 0.001)).limit_length(MAX_MOVE_SPEED)
	elif touching_hand_count > 0:
		# A planted, stationary hand holds the player's position rather than
		# cancelling out the hand movement or allowing drift.
		_horizontal_velocity = Vector3.ZERO
	else:
		# A small amount of carry after the hand leaves the surface makes
		# release feel like Gorilla-style push-off locomotion.
		var stick: Vector2 = left_hand.get_vector2("primary")
		if stick.length() < STICK_DEADZONE:
			stick = Vector2.ZERO

		if stick != Vector2.ZERO:
			var forward: Vector3 = -head.global_basis.z
			forward.y = 0.0
			forward = forward.normalized()
			var right: Vector3 = head.global_basis.x
			right.y = 0.0
			right = right.normalized()
			var move_direction: Vector3 = right * stick.x + forward * (-stick.y)
			if move_direction.length() > 1.0:
				move_direction = move_direction.normalized()
			var target_velocity: Vector3 = move_direction * STICK_WALK_SPEED
			_horizontal_velocity = _horizontal_velocity.move_toward(
				target_velocity, STICK_ACCELERATION * delta
			)
		else:
			_horizontal_velocity = _horizontal_velocity.move_toward(
				Vector3.ZERO, RELEASE_DECELERATION * delta
			)

		xr_origin.position.x += _horizontal_velocity.x * delta
		xr_origin.position.z += _horizontal_velocity.z * delta

	# Stage reference space keeps the tracked player origin at the floor.
	xr_origin.position.y = 0.0

	var half_plate: float = PLATE_SIZE * 0.5 - 2.0
	if absf(xr_origin.position.x) > half_plate or absf(xr_origin.position.z) > half_plate:
		xr_origin.position.x = 0.0
		xr_origin.position.z = 0.0
		_horizontal_velocity = Vector3.ZERO
		_hand_anchors.clear()
		_was_touching_floor.clear()

	_update_hand_dot(_left_dot, left_hand)
	_update_hand_dot(_right_dot, right_hand)


func _hand_is_on_plate(hand_position: Vector3) -> bool:
	# A controller's grip point must get close to the top of the baseplate.
	# The visible dot is clamped to the surface so it cannot disappear below it.
	var half_plate: float = PLATE_SIZE * 0.5
	return (
		hand_position.y <= FLOOR_TOP + HAND_CONTACT_HEIGHT
		and absf(hand_position.x) <= half_plate
		and absf(hand_position.z) <= half_plate
	)


func _build_world() -> void:
	var world_environment := WorldEnvironment.new()
	var environment := Environment.new()
	environment.background_mode = Environment.BG_SKY

	var sky := Sky.new()
	var sky_material := ProceduralSkyMaterial.new()
	sky_material.sky_top_color = Color(0.055, 0.28, 0.78)
	sky_material.sky_horizon_color = Color(0.46, 0.73, 0.97)
	sky_material.sky_curve = 0.18
	sky_material.ground_bottom_color = Color(0.18, 0.27, 0.38)
	sky_material.ground_horizon_color = Color(0.50, 0.72, 0.90)
	sky_material.ground_curve = 0.08
	sky.sky_material = sky_material
	environment.sky = sky
	environment.ambient_light_source = Environment.AMBIENT_SOURCE_SKY
	environment.ambient_light_energy = 0.65
	world_environment.environment = environment
	add_child(world_environment)

	var sunlight := DirectionalLight3D.new()
	sunlight.rotation_degrees = Vector3(-38.0, -25.0, 0.0)
	sunlight.light_energy = 1.2
	sunlight.shadow_enabled = false
	add_child(sunlight)

	var plate := StaticBody3D.new()
	plate.name = "BlackBaseplate"
	add_child(plate)

	var floor_mesh := BoxMesh.new()
	floor_mesh.size = Vector3(PLATE_SIZE, 0.20, PLATE_SIZE)
	var floor_material := StandardMaterial3D.new()
	floor_material.albedo_color = Color(0.008, 0.008, 0.012)
	floor_material.roughness = 1.0

	var floor_visual := MeshInstance3D.new()
	floor_visual.name = "BlackFloorVisual"
	floor_visual.mesh = floor_mesh
	floor_visual.material_override = floor_material
	floor_visual.position.y = FLOOR_TOP - 0.10
	plate.add_child(floor_visual)

	var floor_shape := BoxShape3D.new()
	floor_shape.size = floor_mesh.size
	var collision := CollisionShape3D.new()
	collision.shape = floor_shape
	collision.position.y = FLOOR_TOP - 0.10
	plate.add_child(collision)

	_build_clouds()


func _build_clouds() -> void:
	# Soft white sphere clusters placed around the perimeter, against the blue sky.
	var cloud_material := StandardMaterial3D.new()
	cloud_material.albedo_color = Color(0.96, 0.985, 1.0)
	cloud_material.roughness = 1.0
	cloud_material.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED

	for i: int in range(14):
		var angle: float = float(i) * TAU / 14.0
		var distance: float = 43.0 + float(i % 3) * 4.0
		var cloud_height: float = 8.0 + float(i % 4) * 2.4
		var cluster_scale: float = 2.4 + float(i % 3) * 0.55
		var center := Vector3(cos(angle) * distance, cloud_height, sin(angle) * distance)
		_add_cloud_cluster(center, cluster_scale, cloud_material)


func _add_cloud_cluster(center: Vector3, cloud_scale: float, cloud_material: Material) -> void:
	var blobs: Array[Vector3] = [
		Vector3(-1.0, 0.0, 0.0),
		Vector3(-0.35, 0.34, 0.10),
		Vector3(0.35, 0.45, -0.06),
		Vector3(0.95, 0.12, 0.06),
		Vector3(0.15, -0.08, 0.34)
	]
	var sizes: Array[Vector3] = [
		Vector3(1.15, 0.65, 0.85),
		Vector3(0.82, 0.72, 0.75),
		Vector3(0.92, 0.82, 0.88),
		Vector3(1.05, 0.62, 0.80),
		Vector3(0.88, 0.58, 0.78)
	]

	for i: int in range(blobs.size()):
		var mesh := SphereMesh.new()
		mesh.radius = 1.0
		mesh.height = 2.0
		mesh.radial_segments = 12
		mesh.rings = 8
		var cloud := MeshInstance3D.new()
		cloud.name = "Cloud"
		cloud.mesh = mesh
		cloud.material_override = cloud_material
		cloud.position = center + blobs[i] * cloud_scale
		cloud.scale = sizes[i] * cloud_scale
		cloud.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
		add_child(cloud)


func _make_hand_dot(dot_name: String) -> MeshInstance3D:
	var dot_mesh := SphereMesh.new()
	dot_mesh.radius = HAND_DOT_RADIUS
	dot_mesh.height = HAND_DOT_RADIUS * 2.0
	dot_mesh.radial_segments = 16
	dot_mesh.rings = 8

	var dot_material := StandardMaterial3D.new()
	dot_material.albedo_color = Color.WHITE
	dot_material.roughness = 0.25
	dot_material.emission_enabled = true
	dot_material.emission = Color.WHITE
	dot_material.emission_energy_multiplier = 0.8

	var dot := MeshInstance3D.new()
	dot.name = dot_name
	dot.mesh = dot_mesh
	dot.material_override = dot_material
	dot.visible = false
	add_child(dot)
	return dot


func _update_hand_dot(dot: MeshInstance3D, hand: XRController3D) -> void:
	if dot == null:
		return
	if not _xr_ready or not hand.get_is_active():
		# Never display fake dots in front of the view when controller tracking
		# isn't active. The official OpenXR action map now supplies the grip pose.
		dot.visible = false
		return

	var marker_position: Vector3 = hand.global_position
	marker_position.y = maxf(marker_position.y, FLOOR_TOP + HAND_DOT_RADIUS)
	dot.global_position = marker_position
	dot.visible = true
