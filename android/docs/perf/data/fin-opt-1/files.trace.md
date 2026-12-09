trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     100.1     1.24     2.40
AndroidOwner:measureAndLayout                           168      50.5     0.30     0.64
animation                                                73      44.4     0.61     1.38
compose:lazy:prefetch:execute:urgent                     40      41.3     1.03     1.53
traversal                                                80      28.3     0.35     0.85
draw-VRI[MainActivity]                                   80      27.6     0.35     0.84
input                                                    81      27.0     0.33     0.48
VRI[MainActivity]                                        81      26.8     0.33     0.48
compose:lazy:prefetch:compose                            55      26.2     0.48     0.70
Record View#draw()                                       80      22.5     0.28     0.78
AndroidOwner:onTouch                                     96      20.5     0.21     0.50
Compose:recompose                                        94      19.9     0.21     0.51
AndroidOwner:draw                                        80      19.6     0.24     0.73
compose:lazy:prefetch:measure                            55      18.4     0.33     0.51
TextStringSimpleNode::measure                           108      16.2     0.15     0.35
compose:lazy:prefetch:apply                              55      10.0     0.18     0.32
PausedComposition:applyChanges                           55       9.5     0.17     0.30
AndroidOwner:outOfFrameExecutor                          55       6.1     0.11     0.23
Compose:deactivate                                       56       5.5     0.10     0.21
TextLayout:initLayout                                   108       4.7     0.04     0.10
postAndWait                                              80       4.5     0.06     0.08
Constructing StaticLayout                               108       3.4     0.03     0.07
Compose:onForgotten                                      56       2.9     0.05     0.17
Compose:recordChanges                                    55       2.5     0.05     0.08
Recomposer:recompose                                      3       1.4     0.45     0.54
Compose:onPositionedCallbacks                            83       1.2     0.01     0.03
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         1       0.6     0.63     0.63
deliverInputEvent src=0x# eventTimeNano=# id=0xc#b        2       0.6     0.31     0.34
ViewPostImeInputStage id=0xf#                             1       0.6     0.58     0.58
deliverInputEvent src=0x# eventTimeNano=# id=0xd#         2       0.6     0.29     0.29
ViewPostImeInputStage id=0xc#b                            2       0.6     0.28     0.31
deliverInputEvent src=0x# eventTimeNano=# id=0xf76d2      1       0.6     0.55     0.55
Compose:onRemembered                                     55       0.6     0.01     0.02
ViewPostImeInputStage id=0xd#                             2       0.5     0.27     0.28
ViewPostImeInputStage id=0xf76d2cea                       1       0.5     0.52     0.52
deliverInputEvent src=0x# eventTimeNano=# id=0xd#c80      1       0.5     0.51     0.51
deliverInputEvent src=0x# eventTimeNano=# id=0xdc70c      1       0.5     0.49     0.49
ViewPostImeInputStage id=0xd#c80                          1       0.5     0.48     0.48
ViewPostImeInputStage id=0xdc70c19a                       1       0.5     0.46     0.46

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80     597.7     7.47     8.64
Drawing  0.00  0.00 #.00 #.00                            81     597.6     7.38     8.54
eglSwapBuffersWithDamageKHR                              81     558.9     6.90     8.06
egl::Surface::swapWithDamage                             81     558.4     6.89     8.06
WindowSurfaceVk::swapImpl                                81     558.1     6.89     8.05
WindowSurfaceVk::present                                 81     558.0     6.89     8.05
QueuePresentKHR                                          81     553.0     6.83     7.97
flush commands                                           81      21.8     0.27     0.39
~GraphicBuffer                                           81      17.1     0.21     0.40
freeBuffer                                               81      17.0     0.21     0.40
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      12.0     0.07     0.17
queueBuffer                                             162       9.1     0.06     0.16
dispatchFrameCallbacks                                   79       7.3     0.09     7.25
prepareAndDraw                                            1       7.2     7.23     7.23
ContextVk::flushAndSubmitCommands                       162       5.2     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.7     0.03     0.09
FillRectOp                                              712       3.6     0.01     0.05
Renderer::flushRenderPassCommands                       162       3.6     0.02     0.08
RenderPassCommandBufferHelper::flushToPrimary           162       3.4     0.02     0.08
AtlasTextOp                                             556       3.4     0.01     0.06
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.4     0.04     0.05
SecondaryCommandBuffer::executeCommands                 244       3.0     0.01     0.07
syncFrameState                                           80       2.8     0.04     0.05
PathStencilCoverOp                                      162       2.7     0.02     0.05
prepareTree                                              81       2.5     0.03     0.05
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     45       1.6     0.03     0.05
CircularRRectOp                                         650       1.6     0.00     0.02
Renderer::flushOutsideRPCommands                         82       1.5     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.2     0.02     0.03
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
DrawAtlasPathOp                                         538       1.1     0.00     0.02
Acquire Swap Image Before Swap                           81       1.0     0.01     0.09
query                                                  1863       1.0     0.00     0.00
AcquireNextImageKHR                                      81       1.0     0.01     0.09
CommandQueue::submitCommands                            162       0.8     0.01     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.7     0.01     0.08
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
CircleOp                                                196       0.7     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
